package com.fluxcompute.agent.service;

import com.fluxcompute.agent.config.AgentProperties;
import com.fluxcompute.agent.model.ExecutionResult;
import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.*;
import com.github.dockerjava.core.command.PullImageResultCallback;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.LinkOption;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.springframework.stereotype.Service;

@Service
public class DockerExecutionService {
    private static final String OWNER_LABEL = "com.fluxcompute.agent";
    private static final int MAX_LOG_CHARS = 1_000_000;
    private final DockerClient docker;
    private final AgentProperties properties;
    private final NodeRegistrationService registration;

    public DockerExecutionService(DockerClient docker, AgentProperties properties,
                                  NodeRegistrationService registration) {
        this.docker = docker;
        this.properties = properties;
        this.registration = registration;
    }

    private String owner() { return registration.getBaseUrl() + "#" + registration.getNodeId(); }

    public void recoverContainers() {
        // Only containers created by this node on this server are eligible for recovery cleanup.
        for (var container : docker.listContainersCmd().withShowAll(true)
                .withLabelFilter(Map.of(OWNER_LABEL, owner())).exec()) {
            docker.removeContainerCmd(container.getId()).withForce(true).exec();
        }
    }

    public ExecutionResult execute(long jobId, Path workspace, long cpuNanos, BooleanSupplier allowed) {
        String containerId = null;
        try {
            checkAllowed(allowed);
            if (cpuNanos < 10_000_000L) throw new IllegalArgumentException("A positive enforceable CPU budget is required");
            var info = docker.infoCmd().exec();
            if (!"linux".equals(info.getOsType()) || !Boolean.TRUE.equals(info.getCpuCfsQuota())
                    || !Boolean.TRUE.equals(info.getMemoryLimit())) {
                throw new IllegalStateException("Docker must support Linux CPU quotas and memory limits");
            }
            if (!Files.isRegularFile(workspace.resolve("train.py"), LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalArgumentException("Workspace must contain train.py");
            }
            ensureImageExists(allowed);
            checkAllowed(allowed);
            Path output = workspace.getParent().resolve("output");
            HostConfig host = new HostConfig()
                    .withBinds(new Bind(workspace.toString(), new Volume("/workspace"), AccessMode.ro),
                            new Bind(output.toString(), new Volume("/output"), AccessMode.rw))
                    .withNetworkMode("none").withReadonlyRootfs(true).withCapDrop(Capability.ALL)
                    .withSecurityOpts(List.of("no-new-privileges:true"))
                    .withMemory(properties.getMemoryBytes()).withMemorySwap(properties.getMemoryBytes())
                    .withNanoCPUs(cpuNanos).withPidsLimit(128L)
                    .withLogConfig(new LogConfig(LogConfig.LoggingType.JSON_FILE,
                            Map.of("max-size", "1m", "max-file", "2")))
                    .withTmpFs(Map.of("/tmp", "rw,noexec,nosuid,size=64m"));
            // No GPU devices/runtime are requested. Legacy RUN_JOB is CPU-only.
            containerId = docker.createContainerCmd(properties.getCpuImage())
                    .withName("fluxcompute-" + registration.getNodeId() + "-" + jobId)
                    .withLabels(Map.of(OWNER_LABEL, owner(), "com.fluxcompute.job", Long.toString(jobId)))
                    .withUser(properties.getContainerUser()).withWorkingDir("/workspace").withHostConfig(host)
                    .withEnv("PIP_NO_CACHE_DIR=1", "PYTHONDONTWRITEBYTECODE=1", "NVIDIA_VISIBLE_DEVICES=void")
                    .withCmd("python", "/workspace/train.py").exec().getId();
            checkAllowed(allowed);
            docker.startContainerCmd(containerId).exec();
            long started = System.nanoTime();
            while (true) {
                if (!allowed.getAsBoolean() || Thread.currentThread().isInterrupted()) {
                    docker.killContainerCmd(containerId).exec();
                    return new ExecutionResult("FAILED", -1, "Cancelled: connection/allocation changed\n" + getLogs(containerId));
                }
                if (System.nanoTime() - started > properties.getJobTimeout().toNanos()) {
                    docker.killContainerCmd(containerId).exec();
                    return new ExecutionResult("FAILED", -1, "Execution timeout\n" + getLogs(containerId));
                }
                var state = docker.inspectContainerCmd(containerId).exec().getState();
                if (!Boolean.TRUE.equals(state.getRunning())) {
                    Long code = state.getExitCodeLong();
                    long exitCode = code == null ? -1 : code;
                    return new ExecutionResult(exitCode == 0 ? "COMPLETED" : "FAILED", exitCode, getLogs(containerId));
                }
                Thread.sleep(500);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ExecutionResult.failed("Agent shutting down or job interrupted");
        } catch (Exception e) {
            return ExecutionResult.failed("Sandbox execution failed: " + e.getMessage());
        } finally {
            if (containerId != null) {
                // A failed cleanup is propagated. The coordinator blocks further jobs until recovery succeeds.
                docker.removeContainerCmd(containerId).withForce(true).exec();
            }
        }
    }

    private static void checkAllowed(BooleanSupplier allowed) {
        if (!allowed.getAsBoolean() || Thread.currentThread().isInterrupted()) {
            throw new IllegalStateException("Execution no longer permitted by connection/allocation state");
        }
    }

    private void ensureImageExists(BooleanSupplier allowed) throws Exception {
        try {
            docker.inspectImageCmd(properties.getCpuImage()).exec();
            return;
        } catch (NotFoundException missing) {
            // Preserve automatic image pulling, with a finite deadline and cancellation.
        }
        long started = System.nanoTime();
        try (var callback = new PullImageResultCallback()) {
            docker.pullImageCmd(properties.getCpuImage()).exec(callback);
            while (!callback.awaitCompletion(1, TimeUnit.SECONDS)) {
                checkAllowed(allowed);
                if (System.nanoTime() - started > properties.getImagePullTimeout().toNanos()) {
                    throw new IOException("Docker image pull timed out");
                }
            }
        }
        docker.inspectImageCmd(properties.getCpuImage()).exec();
    }

    private String getLogs(String id) throws Exception {
        StringBuilder logs = new StringBuilder();
        try (var callback = new ResultCallback.Adapter<Frame>() {
            @Override public synchronized void onNext(Frame frame) {
                String text = new String(frame.getPayload(), StandardCharsets.UTF_8);
                int remaining = MAX_LOG_CHARS - logs.length();
                if (remaining > 0) logs.append(text, 0, Math.min(remaining, text.length()));
            }
        }) {
            docker.logContainerCmd(id).withStdOut(true).withStdErr(true).withFollowStream(false).exec(callback);
            if (!callback.awaitCompletion(10, TimeUnit.SECONDS)) throw new IOException("Log collection timed out");
        }
        return logs.toString();
    }
}
