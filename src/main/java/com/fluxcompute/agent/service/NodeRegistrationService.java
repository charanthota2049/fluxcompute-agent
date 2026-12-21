package com.fluxcompute.agent.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fluxcompute.agent.config.AgentProperties;
import com.fluxcompute.agent.model.Allocation;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.net.InetAddress;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

@Service
public class NodeRegistrationService {
    private final RestClient client;
    private final AgentProperties properties;
    private final ResourceMonitoringService resources;
    private final ObjectMapper mapper = new ObjectMapper();
    private final String baseUrl;
    private volatile Long nodeId;
    private volatile Allocation allocation;
    private long restrictionVersion;
    private FileChannel lockChannel;
    private FileLock lock;

    public NodeRegistrationService(RestClient client, AgentProperties properties,
                                   ResourceMonitoringService resources,
                                   @Value("${fluxcompute.server.base-url}") String baseUrl) {
        this.client = client;
        this.properties = properties;
        this.resources = resources;
        this.baseUrl = baseUrl.replaceAll("/+$", "");
    }

    @PostConstruct
    public void initialize() throws Exception {
        if (!properties.isEnabled()) return;
        URI uri = URI.create(baseUrl);
        if (!("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
                || uri.getHost() == null || uri.getRawQuery() != null || uri.getRawUserInfo() != null) {
            throw new IllegalArgumentException("Set FLUXCOMPUTE_SERVER_HOST to the backend device IP, or "
                    + "FLUXCOMPUTE_SERVER_BASE_URL to an HTTP(S) URL without credentials or query");
        }
        if (properties.getToken().isBlank()) {
            throw new IllegalArgumentException("Set FLUXCOMPUTE_AGENT_TOKEN to a provider token before enabling the agent");
        }
        if (properties.getNodeId() != null && properties.getNodeId() <= 0) {
            throw new IllegalArgumentException("Configured node ID must be positive");
        }
        Allocation.validatePercentage(properties.getCpuAllocationPercentage());
        Allocation.validatePercentage(properties.getGpuAllocationPercentage());
        if (properties.getAllocationMaxAge().isNegative() || properties.getAllocationMaxAge().isZero()
                || properties.getJobTimeout().isNegative() || properties.getJobTimeout().isZero()
                || properties.getImagePullTimeout().isNegative() || properties.getImagePullTimeout().isZero()
                || properties.getMemoryBytes() < 6L * 1024 * 1024
                || properties.getMaxDownloadBytes() <= 0 || properties.getMaxExtractedBytes() <= 0
                || properties.getMaxArtifactBytes() <= 0 || properties.getMaxArchiveEntries() <= 0) {
            throw new IllegalArgumentException("Timeouts and file limits must be positive; memory must be at least 6 MiB");
        }
        Files.createDirectories(properties.getStateDirectory());
        lockChannel = FileChannel.open(properties.getStateDirectory().resolve("agent.lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        lock = lockChannel.tryLock();
        if (lock == null) throw new IllegalStateException("Another agent is using this state directory");
        Path identity = properties.getStateDirectory().resolve("identity.json");
        if (Files.exists(identity)) {
            JsonNode saved = mapper.readTree(identity.toFile());
            if (!baseUrl.equals(saved.path("serverBaseUrl").asText())) {
                throw new IllegalStateException("Use a separate state/workload directory for a different server");
            }
            nodeId = positiveId(saved.path("nodeId"));
            if (properties.getNodeId() != null && !nodeId.equals(properties.getNodeId())) {
                throw new IllegalStateException("Configured node ID differs from saved identity; use a separate state directory");
            }
        } else if (properties.getNodeId() != null) {
            nodeId = properties.getNodeId();
            saveIdentity();
        } else if (!properties.isRegister()) {
            throw new IllegalArgumentException("Configure FLUXCOMPUTE_AGENT_NODE_ID or enable first-time registration");
        }
    }

    public synchronized void refresh() throws Exception {
        try {
            if (nodeId == null) register();
            JsonNode node = mapper.readTree(client.get().uri("/api/auth/nodes/{id}", nodeId)
                    .retrieve().body(String.class));
            if (positiveId(node.path("id")) != nodeId.longValue()) {
                throw new IllegalArgumentException("Server returned a different node identity");
            }
            double cpu = percentage(node, "cpuAllocationPercentage");
            double gpu = percentage(node, "gpuAllocationPercentage");
            if (gpu > 0 && !node.path("gpuAvailable").asBoolean()) {
                throw new IllegalArgumentException("Server allocated a GPU to a CPU-only node");
            }
            JsonNode cores = node.path("totalCpuCores");
            if (!cores.isIntegralNumber() || !cores.canConvertToInt() || cores.intValue() <= 0) {
                throw new IllegalArgumentException("Server must provide a positive CPU core count");
            }
            int effectiveCores = Math.min(cores.intValue(), resources.getLogicalCpuCount());
            long budget = Allocation.cpuBudget(effectiveCores, cpu);
            if (allocation != null && (currentAllocation() == null || budget < allocation.cpuNanos())) restrictionVersion++;
            allocation = new Allocation(cpu, gpu, budget, System.nanoTime(), restrictionVersion);
        } catch (Exception e) {
            invalidate();
            throw e;
        }
    }

    private void register() throws Exception {
        if (!properties.isRegister()) throw new IllegalStateException("No registered node identity");
        Path attempted = properties.getStateDirectory().resolve("registration-pending");
        if (Files.exists(attempted)) {
            throw new IllegalStateException("Previous registration outcome is unknown. Find the node on the server and configure its ID before restarting; do not register repeatedly");
        }
        var info = resources.getCurrentResources();
        if (!info.isGpuAvailable() && properties.getGpuAllocationPercentage() > 0) {
            throw new IllegalArgumentException("GPU allocation must be zero when no GPU is detected");
        }
        String host = properties.getHostAddress().isBlank()
                ? InetAddress.getLocalHost().getHostAddress() : properties.getHostAddress();
        var request = Map.of("nodeName", properties.getNodeName(), "hostAddress", host,
                "totalCpuCores", resources.getLogicalCpuCount(), "totalStorage", info.getTotalStorage(),
                "availableStorage", info.getFreeStorage(), "gpuAvailable", info.isGpuAvailable(),
                "cpuAllocationPercentage", properties.getCpuAllocationPercentage(),
                "gpuAllocationPercentage", properties.getGpuAllocationPercentage());
        // The server has no registration idempotency key. Never blindly repeat a POST after a lost reply.
        Files.writeString(attempted, "Registration may have reached " + baseUrl, StandardOpenOption.CREATE_NEW);
        JsonNode response = mapper.readTree(client.post().uri("/api/auth/nodes")
                .contentType(MediaType.APPLICATION_JSON).body(request).retrieve().body(String.class));
        long registeredId = positiveId(response.path("id"));
        nodeId = registeredId;
        saveIdentity();
        Files.deleteIfExists(attempted);
    }

    private void saveIdentity() throws Exception {
        AtomicFiles.write(properties.getStateDirectory().resolve("identity.json"),
                mapper.writeValueAsBytes(Map.of("serverBaseUrl", baseUrl, "nodeId", nodeId)));
    }

    static long positiveId(JsonNode value) {
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.longValue() <= 0) {
            throw new IllegalArgumentException("Expected a positive integral ID");
        }
        return value.longValue();
    }

    private static double percentage(JsonNode node, String field) {
        if (!node.path(field).isNumber()) throw new IllegalArgumentException("Missing numeric " + field);
        double value = node.path(field).doubleValue();
        Allocation.validatePercentage(value);
        return value;
    }

    public synchronized void invalidate() {
        allocation = null;
        restrictionVersion++;
    }

    public Allocation currentAllocation() {
        Allocation current = allocation;
        if (current == null || System.nanoTime() - current.refreshedAtNanos()
                > properties.getAllocationMaxAge().toNanos()) return null;
        return current;
    }

    public Long getNodeId() { return nodeId; }
    public String getBaseUrl() { return baseUrl; }

    @PreDestroy
    public void close() throws Exception {
        if (lock != null) lock.release();
        if (lockChannel != null) lockChannel.close();
    }
}
