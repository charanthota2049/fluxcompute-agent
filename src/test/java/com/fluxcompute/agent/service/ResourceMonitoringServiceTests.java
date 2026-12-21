package com.fluxcompute.agent.service;

import java.io.IOException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ResourceMonitoringServiceTests {
    @Test void parsesExistingServerGpuContract() {
        var gpus = ResourceMonitoringService.parseGpus("0, GPU-123, NVIDIA GPU, 6144, 5818, 8, 0\n");
        assertEquals(1, gpus.size());
        assertEquals(5818, gpus.getFirst().getFreeVramMb());
        assertTrue(gpus.getFirst().isIdle());
    }
    @Test void unknownUtilizationNeverBecomesAnIdleGpu() {
        assertTrue(ResourceMonitoringService.parseGpus("0, GPU-123, GPU, 6144, 5818, 8, N/A").isEmpty());
    }
    @Test void stalledGpuProcessCannotBlockAtReadLine() throws Exception {
        Process process = new ProcessBuilder("sleep", "5").start();
        long start = System.nanoTime();
        assertThrows(IOException.class, () -> ResourceMonitoringService.readProcess(process, 50, TimeUnit.MILLISECONDS));
        assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(2));
        assertTrue(process.waitFor(1, TimeUnit.SECONDS));
    }
}
