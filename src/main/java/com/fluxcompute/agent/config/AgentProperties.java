package com.fluxcompute.agent.config;

import java.nio.file.Path;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@ConfigurationProperties("fluxcompute.agent")
public class AgentProperties {
    private boolean enabled = true;
    private Long nodeId;
    private String token = "";
    private boolean register = false;
    private String nodeName = "FluxCompute provider";
    private String hostAddress = "";
    private double cpuAllocationPercentage = 0;
    private double gpuAllocationPercentage = 0;
    private Path stateDirectory = Path.of("agent-state");
    private Path workloadsDirectory = Path.of("agent-workloads");
    private Duration allocationMaxAge = Duration.ofSeconds(20);
    private Duration jobTimeout = Duration.ofMinutes(10);
    private Duration imagePullTimeout = Duration.ofMinutes(5);
    private String cpuImage = "charanthota2049/majorproject:cpu-1.0";
    private String containerUser = "1000:1000";
    private long memoryBytes = 512L * 1024 * 1024;
    private long maxDownloadBytes = 100L * 1024 * 1024;
    private long maxExtractedBytes = 500L * 1024 * 1024;
    private long maxArtifactBytes = 50L * 1024 * 1024;
    private int maxArchiveEntries = 10_000;
}
