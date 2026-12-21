# FluxCompute Agent

The provider-side Java 21 / Spring Boot agent for FluxCompute. It registers a provider machine (or uses an existing node), reads sharing limits from the server, reports hardware metrics, and runs CPU workloads in Docker.

See [the implementation guide](docs/agent-server-integration.md) for a file-by-file explanation of the changes, failure policies, and server work still needed.

The planned ML/DL manifest v1 contract has [CPU/GPU example workloads and ZIP packages](examples/workloads/README.md). Its canonical specification and JSON Schema are in the backend project's `docs/` directory. This is a design contract; manifest-driven execution and GPU assignment are not yet implemented.

## Backend authentication upgrade

The backend now requires `FLUXCOMPUTE_JWT_SECRET`. After the server signing-key change, log in again and update `FLUXCOMPUTE_AGENT_TOKEN`. Upgrade both projects together. Legacy pending jobs without a server assignment cannot upload results automatically. See the backend project's `docs/security-step2.md` for setup and the admin-only manual dispatch request.

## Requirements

- Java 21 or newer and Docker with Linux containers, CPU quotas, and memory limits.
- A running FluxCompute server implementing the current node registration/allocation endpoints.
- A valid provider, hybrid, or admin bearer token. Supply it through your environment or deployment secret manager.
- One agent instance per provider node. Keep its state and workload directories across restarts.
- Docker access for the agent user. The container UID/GID must be able to write the job output directory.

The default image is `charanthota2049/majorproject:cpu-1.0`; the agent pulls it when missing, with a five-minute timeout. Your existing image choice and automatic-pull behavior are preserved. To use the bundled Dockerfile instead:

```bash
docker build -f Dockerfile.ml-sandbox -t fluxcompute-python-ml:1.0 .
export FLUXCOMPUTE_AGENT_CPU_IMAGE=fluxcompute-python-ml:1.0
```

## Start with an existing registered node

Set `FLUXCOMPUTE_AGENT_TOKEN` securely to your provider token, then:

```bash
export FLUXCOMPUTE_SERVER_HOST=192.168.1.10
export FLUXCOMPUTE_AGENT_NODE_ID=7
./mvnw spring-boot:run
```

Use HTTPS for a remote server; the WebSocket scheme automatically becomes WSS. A node ID alone is not a credential. The server binds the WebSocket to the authenticated node owner and rejects duplicate live sessions. The token must belong to that owner, including when using an admin account.

Replace `192.168.1.10` with the **backend device's IP**, not the agent's own IP. Set this on every agent. `FLUXCOMPUTE_SERVER_PORT` defaults to `8080`; set it if the backend uses another port. There is no localhost fallback. All registration, allocation, download, result-upload, and WebSocket traffic uses this configured address.

For HTTPS or a backend path prefix, set `FLUXCOMPUTE_SERVER_BASE_URL` instead (for example `https://compute.example.com/backend`); it overrides the host and port settings. For an IPv6 literal, use brackets in the host, such as `[2001:db8::10]`.

The backend listens on all interfaces (`0.0.0.0`) by default. Its listening address and port can be configured with `FLUXCOMPUTE_BACKEND_BIND_ADDRESS` and `FLUXCOMPUTE_BACKEND_PORT`. Agents need network access to that port. The agent opens the connection; jobs return over the same WebSocket, so inbound access to agent port `8081` is unnecessary. Reserve a stable backend IP on your network. Existing saved agent identities are bound to the previous server URL; changing from localhost to an IP requires following the separate state/workload directory instructions below and configuring the existing node ID.

The agent reads the node's saved CPU/GPU percentages; it does not overwrite provider settings on startup. Existing legacy nodes must have valid allocation values, a CPU core count, and server-side ownership.

## Register a new machine

Set `FLUXCOMPUTE_AGENT_TOKEN` securely first. With no configured or saved node ID:

```bash
export FLUXCOMPUTE_SERVER_HOST=192.168.1.10
export FLUXCOMPUTE_AGENT_REGISTER=true
export FLUXCOMPUTE_AGENT_NODE_NAME='My provider laptop'
export FLUXCOMPUTE_AGENT_HOST_ADDRESS=192.168.1.20
export FLUXCOMPUTE_AGENT_CPU_ALLOCATION_PERCENTAGE=50
export FLUXCOMPUTE_AGENT_GPU_ALLOCATION_PERCENTAGE=0
./mvnw spring-boot:run
```

CPU cores, storage, and GPU presence are detected locally. The server returns the node ID, which is saved in `agent-state/identity.json`. Tokens are never saved there. Later starts reuse this ID, even if `REGISTER=true` remains set. Registration defaults to disabled; initial sharing defaults to zero.

The server has no idempotent registration API. If registration's outcome is ambiguous, `agent-state/registration-pending` prevents repeated POSTs that could create duplicate nodes. Find the registered node on the server, set `FLUXCOMPUTE_AGENT_NODE_ID`, and restart. If you confirm no node was created, stop the agent and remove only the `registration-pending` marker before retrying registration.

## Change sharing limits

Use the existing frontend/server API:

```http
PATCH /api/auth/nodes/7/allocation
Authorization: Bearer <provider-token>
Content-Type: application/json

{"cpuAllocationPercentage":25,"gpuAllocationPercentage":0}
```

The agent refreshes `GET /api/auth/nodes/{id}` every five seconds. Local registration percentage settings are used only when creating a node.

- CPU budget = logical CPU count × percentage / 100. Eight CPUs at 50% give a four-CPU aggregate budget.
- Exactly one job may be active. Its Docker CPU quota is bounded by that budget.
- A zero CPU allocation prevents execution. An unrepresentably small positive quota fails closed rather than becoming unlimited.
- A reduction cancels an active job, including during preparation. A later increase does not revive it. New jobs use the refreshed budget.
- Disconnects, failed refreshes, or settings older than 20 seconds also cancel work and block new admission.
- Cancellation is checked during transfers and every 500 ms while waiting on a running container. Docker/HTTP calls have their own timeouts, so this is not a hard real-time stop guarantee.

## GPU behavior

Hardware telemetry retains the existing `gpuAvailable` and `gpus` fields. NVIDIA runtime configuration is reported separately from hardware presence.

**Execution is CPU-only.** No GPU devices are passed to containers, including when a provider stores a positive GPU percentage. The current `RUN_JOB` message has no GPU requirements or device assignment. Fractional GPU compute enforcement needs a hardware-specific policy and a coordinated server contract; it is not implemented by limiting VRAM.

An optional `agentState` heartbeat object reports this limitation, allocation freshness, CPU budget, and active job. The current server ignores that extension; its frontend DTO still exposes the existing CPU/GPU metrics only.

## Workload contract

The supported server message is exactly:

```json
{"type":"RUN_JOB","jobId":2,"workloadId":4}
```

IDs must be positive integers. Unknown job fields are rejected with a failed result rather than silently ignoring possible GPU/resource requirements. Other message types are ignored until a server protocol defines them.

The agent downloads `GET /api/workloads/{id}/download?jobId={jobId}` and sends `X-FluxCompute-Node-Id` with its bearer token. The server requires a matching job assignment to that node. A workload ZIP must contain `train.py` at its root. Dependencies must already be in the configured image: containers have no network access. `/workspace` is read-only and generated files go in `/output`.

Docker runs as UID/GID `1000:1000` by default with a read-only root filesystem, no network, dropped capabilities, no-new-privileges, CPU/memory/PID limits, and limited logs. If your host account uses a different UID/GID, configure `fluxcompute.agent.container-user` to a suitable non-root identity with output-directory access.

Completed and failed results use:

```http
POST /api/jobs/{jobId}/result
Content-Type: multipart/form-data
```

Fields: `status`, `exitCode`, `logs`, `artifacts`. The request also sends `X-FluxCompute-Node-Id` and the provider bearer token; only the assigned node owner can upload results. The actual container exit code is sent; `-1` means no normal exit code was available (preparation failure, timeout, cancellation, or restart). Failure without output still includes a valid empty ZIP, as the current server requires an artifacts part.

## Recovery and files

```text
agent-state/
  agent.lock
  identity.json
  jobs/<jobId>.json                 # RUNNING, PENDING, or UPLOADED
agent-workloads/
  nodes/<nodeId>/jobs/<jobId>/
    workload.zip
    workspace/
    output/
    artifacts.zip
```

Job IDs are not rerun after duplicate delivery or restart. Pending results retry every ten seconds, including after restart. Uploads are at-least-once: a lost response may cause the same result to be uploaded again. The existing server overwrites the same job artifact file; future job-state persistence must also be idempotent.

On startup/reconnect, the agent removes leftover Docker containers labeled for this server/node and marks interrupted jobs failed. A process killed abruptly cannot stop its containers until the agent restarts. Keep the ledger; removing it loses duplicate protection. Retained output needs an operator-managed disk quota/retention policy. ZIP and artifact size limits do not cap disk writes while a container is running.

The new directory layout leaves the previously committed `agent-workloads/jobs/2` example untouched. Runtime directories are now ignored by Git; already-tracked example files are not automatically untracked.

Use separate state **and** workload directories for a different server/node. Saved identity mismatches stop startup. Do not run the same node from multiple independent directories or machines.

## Configuration

All settings below use the `fluxcompute.agent.` prefix and support Spring environment binding (for example `FLUXCOMPUTE_AGENT_NODE_ID`). Scheduler interval settings are milliseconds.

| Setting | Default / meaning |
| --- | --- |
| `enabled` | `true`; `false` disables server activity for local diagnostics/tests |
| `node-id` | Existing node ID; otherwise load saved identity/register |
| `token` | Required provider bearer token when enabled |
| `register` | `false`; explicitly opt into first-time registration |
| `node-name`, `host-address` | Registration name and address; address auto-detected if omitted |
| `cpu-allocation-percentage`, `gpu-allocation-percentage` | `0`, `0`; registration choices only |
| `state-directory`, `workloads-directory` | `agent-state`, `agent-workloads` |
| `allocation-refresh-ms`, `allocation-max-age` | `5000`, `20s` |
| `heartbeat-ms`, `result-retry-ms` | `3000`, `10000` |
| `cpu-image` | `charanthota2049/majorproject:cpu-1.0` |
| `docker-host` | `unix:///var/run/docker.sock`; use a local daemon for bind mounts |
| `container-user` | `1000:1000` |
| `memory-bytes` | `536870912` (512 MiB); independent of CPU percentage |
| `job-timeout`, `image-pull-timeout` | `10m`, `5m` |
| `max-download-bytes` | `104857600` (100 MiB) |
| `max-extracted-bytes` | `524288000` (500 MiB) |
| `max-artifact-bytes` | `52428800` (50 MiB, both raw output total and ZIP) |
| `max-archive-entries` | `10000` |

The server's own multipart limits may be smaller; configure the agent and server consistently. A rejected upload remains pending.

Read-only resource diagnostics listen on `127.0.0.1:8081/`. There is no inbound agent WebSocket, `/docker/ml`, or `/docker/test` endpoint. `server.address` and `server.port` remain configurable.

## Verification

```bash
./mvnw -o test
./mvnw -o -DskipTests package
```

Use Maven without `-o` if dependencies have not yet been downloaded. Tests use mock server/Docker clients and temporary directories; the context test disables server activity. They do not execute a real workload, register a real provider, or require a running Docker daemon.
