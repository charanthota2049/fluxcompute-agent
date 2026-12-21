package com.fluxcompute.agent.service;

import com.fluxcompute.agent.model.GpuInfo;
import com.fluxcompute.agent.model.ResourceInfo;
import com.github.dockerjava.api.DockerClient;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.stereotype.Service;
import oshi.SystemInfo;

@Service
public class ResourceMonitoringService {
    private final SystemInfo systemInfo;
    private final DockerClient docker;
    private long[] previousTicks;
    private volatile boolean nvidiaRuntimeConfigured;
    private long runtimeCheckedAt;

    public ResourceMonitoringService(SystemInfo systemInfo, DockerClient docker) {
        this.systemInfo = systemInfo;
        this.docker = docker;
        previousTicks = systemInfo.getHardware().getProcessor().getSystemCpuLoadTicks();
    }

    public int getLogicalCpuCount() {
        return systemInfo.getHardware().getProcessor().getLogicalProcessorCount();
    }

    public synchronized ResourceInfo getCurrentResources() {
        ResourceInfo info = new ResourceInfo();
        var processor = systemInfo.getHardware().getProcessor();
        info.setCpuUsage(processor.getSystemCpuLoadBetweenTicks(previousTicks) * 100);
        previousTicks = processor.getSystemCpuLoadTicks();
        var memory = systemInfo.getHardware().getMemory();
        info.setTotalMemory(memory.getTotal());
        info.setAvailableMemory(memory.getAvailable());
        info.setMemoryUsage(memory.getTotal() == 0 ? 0
                : (double) (memory.getTotal() - memory.getAvailable()) / memory.getTotal() * 100);
        long total = 0;
        long free = 0;
        for (var fileStore : systemInfo.getOperatingSystem().getFileSystem().getFileStores()) {
            total += fileStore.getTotalSpace();
            free += fileStore.getUsableSpace();
        }
        info.setTotalStorage(total);
        info.setFreeStorage(free);
        var gpus = detectGpus();
        info.setGpus(gpus);
        info.setGpuAvailable(!gpus.isEmpty());
        return info;
    }

    // Hardware presence and container-runtime configuration are different capabilities.
    public synchronized boolean isNvidiaRuntimeConfigured() {
        long now = System.nanoTime();
        if (runtimeCheckedAt == 0 || now - runtimeCheckedAt > TimeUnit.SECONDS.toNanos(30)) {
            try {
                var runtimes = docker.infoCmd().exec().getRuntimes();
                nvidiaRuntimeConfigured = runtimes != null && runtimes.containsKey("nvidia");
            } catch (Exception e) {
                nvidiaRuntimeConfigured = false;
            }
            runtimeCheckedAt = now;
        }
        return nvidiaRuntimeConfigured;
    }

    private List<GpuInfo> detectGpus() {
        Process process = null;
        try {
            process = new ProcessBuilder("nvidia-smi",
                    "--query-gpu=index,uuid,name,memory.total,memory.free,memory.used,utilization.gpu",
                    "--format=csv,noheader,nounits").redirectErrorStream(true).start();
            return parseGpus(readProcess(process, 5, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return List.of();
        } catch (Exception e) {
            return List.of();
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
        }
    }

    static String readProcess(Process process, long timeout, TimeUnit unit) throws Exception {
        FutureTask<byte[]> output = new FutureTask<>(() -> process.getInputStream().readNBytes(65_537));
        Thread reader = Thread.ofVirtual().start(output);
        try {
            if (!process.waitFor(timeout, unit)) throw new IOException("GPU query timed out");
            byte[] bytes = output.get(1, TimeUnit.SECONDS);
            if (process.exitValue() != 0 || bytes.length > 65_536) throw new IOException("GPU query failed/too large");
            return new String(bytes, StandardCharsets.UTF_8);
        } finally {
            process.destroyForcibly();
            process.getInputStream().close();
            reader.interrupt();
        }
    }

    static List<GpuInfo> parseGpus(String csv) {
        List<GpuInfo> result = new ArrayList<>();
        for (String line : csv.lines().toList()) {
            String[] parts = line.split(",\\s*");
            if (parts.length != 7) continue;
            try {
                int index = Integer.parseInt(parts[0].trim());
                long total = Long.parseLong(parts[3].trim());
                long free = Long.parseLong(parts[4].trim());
                long used = Long.parseLong(parts[5].trim());
                int utilization = Integer.parseInt(parts[6].trim());
                if (index < 0 || total <= 0 || free < 0 || used < 0 || free > total || utilization < 0 || utilization > 100) continue;
                result.add(new GpuInfo(index, parts[1].trim(), parts[2].trim(), total, free, used,
                        utilization, free >= 2048 && utilization <= 20));
            } catch (NumberFormatException invalidMetric) {
                // Unknown metrics are not zero utilization and must not mark a GPU idle.
            }
        }
        return result;
    }
}
