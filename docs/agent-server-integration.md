# Agent changes for the current FluxCompute server

This implementation follows the pasted server discussion and the local `../fluxCompute` checkout. This guide originally described agent-only changes. Step 2 subsequently added server authentication and assignment checks; see the backend `docs/security-step2.md` for the current access contract. The server stores provider allocations and accepts the existing flat resource report; it does not yet push versioned allocation messages or model GPU job requirements.

## Registration and configuration

- **`config/AgentProperties.java` (new):** centralizes provider identity, registration choices, persistent directories, image, timeouts, memory, and transfer limits. Defaults disable sharing until the provider/server supplies a positive allocation.
- **`config/BackendClientConfig.java` (new):** creates a shared REST client with the provider bearer token, a 10-second connection timeout, and a 30-second read timeout. Registration, allocation reads, workload downloads, and result uploads use it. Tokens stay out of persisted identity and logs.
- **`service/NodeRegistrationService.java` (new):** implements authenticated registration using exactly the current registration DTO. It discovers hardware, saves the returned ID bound to the server URL, reuses that identity, and refuses a conflicting server/node configuration. It obtains current allocations from the existing node GET endpoint rather than inventing a WebSocket configuration command. Missing/invalid settings fail closed. A state-directory file lock prevents two local processes from sharing the same ledger. A registration-attempt marker prevents duplicate registrations after ambiguous failures.
- **`model/Allocation.java` (new):** validates percentages and calculates Docker NanoCPUs from total logical cores. It uses the smaller of the registered and locally detected core counts. It rejects a nonzero budget below Docker's enforceable minimum instead of rounding upward. A local restriction counter ensures that a job cancelled by a reduction cannot resume merely because a later poll increases the allocation. This counter is not a server configuration version.
- **`AgentApplication.java`:** enables configuration binding and Spring-managed scheduled tasks.
- **`application.properties`:** configures the backend through `FLUXCOMPUTE_SERVER_HOST` (the backend device IP) and optional `FLUXCOMPUTE_SERVER_PORT` (default `8080`), with `FLUXCOMPUTE_SERVER_BASE_URL` taking precedence for a full URL. No localhost fallback is used. Keeps credentials external, defaults local diagnostics to loopback, and uses four scheduler threads so result uploads/configuration refresh/heartbeats do not block one another.
- **`config/DockerConfig.java`:** makes the Docker endpoint configurable while retaining the existing connection and response timeouts. Bind-mount paths require a daemon on the agent machine.

## Connection and telemetry

- **`service/AgentWebSocketClient.java`:** replaces hardcoded localhost/node 1 with the configured HTTP(S) server and saved node ID. It refreshes allocations before connecting and while connected, derives WS/WSS automatically, supplies the bearer header, retries with capped backoff, and closes late handshakes. It cleans up interrupted containers before allowing work after restart. Allocation refresh failure invalidates settings and disconnects; recovery requires fresh settings.
- **`service/AgentStatusService.java`:** replaces the unmanaged scheduler with a managed scheduled method. It preserves all flat CPU/RAM/storage/GPU fields expected by `ResourceStatusResponse.fromAgentStatus`. Session close clears only the matching session, so an old close event cannot clear a newer connection. It sends an optional `agentState` object with allocation freshness, CPU budget, active job ID, active reserved CPU quota, and explicit unsupported GPU-execution/percentage-enforcement flags. The current server ignores this object; extending frontend DTOs is separate work. The active quota is the admitted job's reservation, including preparation, rather than measured utilization.
- **`service/ResourceMonitoringService.java`:** adds logical CPU count for registration; replaces the one-second sleep with CPU sampling between observations; uses usable storage; reads GPU process output concurrently with a deadline and output cap; rejects unknown GPU values instead of treating them as zero/idle. It removes the always-true NVIDIA-runtime stub. Runtime registration in Docker is checked separately from GPU hardware detection; it does not claim GPU execution is supported.
- **`model/ResourceInfo.java` and `model/GpuInfo.java`:** kept compatible with the existing wire fields; no nested `cpuResources` object is sent. Grouping remains the server's responsibility.

## Admission and execution

- **`service/AgentMessageHandler.java`:** accepts only the current connection's messages and validates positive integral job/workload IDs. The current `RUN_JOB` schema supports only `type`, `jobId`, and `workloadId`. Unknown job fields generate a failed result so future resource requirements cannot be silently ignored. It delegates execution and clears failed/closed sessions. It does not invent start/cancel acknowledgement messages the server cannot process.
- **`service/JobExecutionService.java` (new):** allows one active job, executes it on a worker thread, and rejects work while busy, disconnected, uninitialized, stale, or CPU-disabled. This makes the node-wide CPU budget apply across all managed jobs without oversubscription. Duplicate IDs are ignored using the durable ledger. Reductions/disconnects/configuration failure invalidate the admission decision; increases affect new jobs and do not enlarge a running job's reservation. Ordinary preparation/execution failures are persisted. Failed container cleanup blocks admission until cleanup succeeds.
- **`service/DockerExecutionService.java`:** preserves the user's CPU image and automatic pull, with a bounded/cancellable pull. Applies the provider-derived CPU limit instead of a hardcoded single CPU. Checks Linux CPU quota/memory support and retains network isolation, non-root default user, read-only workspace/root, capability restrictions, memory/PID/tmpfs limits. Adds bounded Docker log rotation, a finite log-fetch timeout, owner/job labels, interruption recovery, and actual exit-code reporting. Active work is killed when its admission becomes invalid or its runtime expires. Cleanup is required before another job can start. No GPU devices are exposed.
- **`model/ExecutionResult.java` (new):** carries status, actual exit code, and logs together. `-1` denotes an execution without a normal exit code. This fixes the previous call that accidentally sent `workloadId` as `exitCode`.

Only one CPU job runs at a time; this is intentionally conservative. GPU execution, multi-job quota partitioning, and arbitrary commands/entrypoints are not supported by the current server contract. The bundled workload still runs `python /workspace/train.py`.

## Files and result reliability

- **`service/WorkloadDownloadService.java`:** streams downloads to disk instead of loading the entire ZIP into memory. Checks HTTP status, download size, extracted size, entry count, cancellation, traversal, duplicate entries, and a root `train.py`. Uses a fresh per-node/per-job workspace so retries cannot mix old output into new jobs. It preserves the read-only workspace / writable output mount convention.
- **`service/JobStore.java` (new):** maintains a local ledger (`RUNNING`, `PENDING`, `UPLOADED`) and a node-specific workload directory. Claims each job once; results are durable before upload; interrupted jobs become failed after container cleanup on restart. A duplicate never causes execution again. IDs and result records must be retained for this guarantee. These states are internal, not new server message types.
- **`service/AtomicFiles.java` (new):** writes identity/ledger updates via temporary files and an atomic rename where supported, reducing torn files after a crash. This is not a claim of full power-loss durability; filesystem and storage guarantees still apply.
- **`service/JobResultUploadService.java`:** persists terminal results before network I/O and retries pending uploads every ten seconds. It streams the archive from disk, limits logs/artifact sizes/entry counts, rejects symlinks and non-regular artifact files, and sends a valid empty ZIP when no output exists. Unsafe/oversized output becomes a reported failure rather than preventing all terminal reporting. The multipart endpoint/field names remain unchanged. Uploads are at-least-once, so a server response lost before the local ledger update can cause an identical retry.
- **`.gitignore`:** excludes new runtime state/workloads. Previously tracked sample ZIP/model files are left as they were; ignoring a path does not untrack it.

The agent still needs operator-managed disk quotas and retention. Bounding downloaded/extracted/archived data does not limit a running workload's output writes. Ledger entries and pending results must not be removed automatically before a coordinated retention policy exists. A stopped or killed JVM cannot issue Docker cancellation until recovery runs; supervisor restart and daemon monitoring remain deployment concerns.

## Local endpoints

- **`config/WebSocketConfig.java` (removed):** the agent is a WebSocket client. Its old inbound endpoint exposed the same execution handler outside the controlled server connection.
- **`controller/OshiController.java`:** retains only read-only resource diagnostics. Removes `/docker/ml` (caller-supplied host path execution) and `/docker/test` (Docker diagnostics).
- **`dto/PathDto.java` (removed):** obsolete after removing host-path execution.

## Tests and documentation

- **`AgentApplicationTests.java`:** disables agent server activity during the context smoke test, avoiding registration or connections from tests.
- **`AllocationTests.java`:** CPU budget math, zero allocation, invalid values, and too-small quotas.
- **`NodeRegistrationServiceTests.java`:** registration payload/authentication, saved identity, authoritative server settings, allocation changes/staleness/failure, ambiguous POST handling, and WS/WSS URI construction.
- **`AgentStatusServiceTests.java`:** flat payload compatibility, GPU limitation reporting, and stale-session close handling.
- **`AgentMessageHandlerTests.java`:** current message contract, invalid/fractional IDs, unsupported GPU extensions, and session cleanup.
- **`JobExecutionServiceTests.java`:** single-job admission, disconnect/reduction behavior, duplicate protection, preparation failure, and correct successful exit codes.
- **`DockerExecutionServiceTests.java`:** Docker CPU/security configuration, actual nonzero exit code, success, zero sharing, missing enforcement capability, timeout, and cleanup using a mocked daemon.
- **`WorkloadDownloadServiceTests.java`:** fresh extraction, ZIP traversal, expansion limits, bounded copies, and cancellation.
- **`JobResultUploadServiceTests.java`:** failure with no output, a valid empty ZIP, retry persistence, duplicate/restart behavior, symlink rejection, and oversized artifact failure.
- **`ResourceMonitoringServiceTests.java`:** GPU field parsing, unknown metrics, and subprocess timeout behavior.
- **`src/test/resources/mockito-extensions/org.mockito.plugins.MockMaker`:** uses subclass mocks, so ordinary mocks do not depend on runtime instrumentation attachment. Tests do not mock final classes.
- **`README.md`:** replaces stale setup/runtime instructions with token/node setup, opt-in registration, allocation polling, current workload/result contracts, recovery policies, configuration defaults, and limits.
- **`docs/agent-server-integration.md`:** this file records each implementation change and the remaining server work.

`pom.xml`, Maven wrappers, the sandbox Dockerfile, OSHI configuration, and the sample training files did not need functional changes.

## Required server follow-up

1. **Completed in Step 2:** authenticate agent WebSocket identity, bind it to the owning provider/node, reject duplicate live sessions, and authorize downloads/results against persisted assignments. The updated agent supplies node headers and the download job ID.
2. Update node status and `lastHeartbeat` from authenticated sessions/heartbeats. Registration currently starts a node `OFFLINE`; the current handler only logs metrics.
3. Persist job status, exit code, and logs idempotently. The current result controller saves the ZIP and returns a response but does not update a job lifecycle.
4. Add versioned allocation push plus acknowledgement if immediate updates are required. Until then, GET polling is the working integration. The local restriction counter is not an acknowledgement of a server configuration version.
5. Add explicit CPU/GPU job requirements, device policy, and a defined fractional-GPU enforcement or scheduling policy before enabling GPU execution. Decide how CPU allocation zero applies to CPU resources required by GPU workloads.
6. Define start/cancel/rejection acknowledgement messages, cancellation IDs, and retry/attempt semantics before adding them to the agent. Currently cancellations and rejections use `FAILED` via the existing result endpoint; new attempts need new job IDs.
7. Extend the server resource DTO/forwarding path if the frontend must display `agentState`, enforcement limitations, or active jobs. Frontend delivery was explicitly not implemented in the pasted discussion.
8. Align multipart upload limits, retention, registration idempotency, and token renewal with the agent deployment. Token renewal is currently an operator action followed by an agent restart.
