package com.fluxcompute.agent.service;

import com.fluxcompute.agent.model.Allocation;
import com.fluxcompute.agent.model.ExecutionResult;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class JobExecutionService {
    private static final Logger log = LoggerFactory.getLogger(JobExecutionService.class);
    private final NodeRegistrationService registration;
    private final AgentStatusService status;
    private final JobStore store;
    private final WorkloadDownloadService downloads;
    private final DockerExecutionService docker;
    private final JobResultUploadService results;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private boolean busy;
    private boolean recovered;
    private volatile boolean stopping;

    public JobExecutionService(NodeRegistrationService registration, AgentStatusService status, JobStore store,
                               WorkloadDownloadService downloads, DockerExecutionService docker,
                               JobResultUploadService results) {
        this.registration = registration;
        this.status = status;
        this.store = store;
        this.downloads = downloads;
        this.docker = docker;
        this.results = results;
    }

    public synchronized void recoverBeforeConnect() throws Exception {
        if (recovered || busy) return;
        docker.recoverContainers();
        store.recoverInterrupted();
        recovered = true;
    }

    public synchronized void submit(long jobId, long workloadId) throws Exception {
        if (!store.claim(jobId, workloadId)) {
            log.info("Ignoring duplicate job {} (result retained in ledger)", jobId);
            return;
        }
        Allocation allocation = registration.currentAllocation();
        if (stopping || !recovered || busy || !status.isConnected() || allocation == null || allocation.cpuNanos() == 0) {
            results.saveResult(jobId, ExecutionResult.failed("Agent unavailable, busy, or CPU sharing disabled"));
            return;
        }
        busy = true;
        status.setActiveJob(jobId, allocation.cpuNanos());
        worker.submit(() -> run(jobId, workloadId, allocation));
    }

    public synchronized void reject(long jobId, long workloadId, String reason) throws Exception {
        if (store.claim(jobId, workloadId)) results.saveResult(jobId, ExecutionResult.failed(reason));
    }

    private boolean permitted(Allocation admitted) {
        Allocation current = registration.currentAllocation();
        return !stopping && status.isConnected() && current != null && current.cpuNanos() > 0
                && current.restrictionVersion() == admitted.restrictionVersion()
                && current.cpuNanos() >= admitted.cpuNanos();
    }

    private void run(long jobId, long workloadId, Allocation allocation) {
        boolean healthy = true;
        try {
            BooleanSupplier allowed = () -> permitted(allocation);
            var zip = downloads.downloadWorkload(workloadId, jobId, allowed);
            var workspace = downloads.extractWorkload(zip, jobId, allowed);
            ExecutionResult result;
            try {
                result = docker.execute(jobId, workspace, allocation.cpuNanos(), allowed);
            } catch (Exception cleanupFailure) {
                healthy = false;
                result = ExecutionResult.failed("Container cleanup failed; further jobs blocked pending recovery");
            }
            results.saveResult(jobId, result);
            log.info("Job {} finished with {} (exit {})", jobId, result.status(), result.exitCode());
        } catch (Exception e) {
            try {
                results.saveResult(jobId, ExecutionResult.failed("Job preparation failed: " + e.getMessage()));
            } catch (Exception saveError) {
                healthy = false;
                log.error("Cannot persist job {} result; further admission blocked", jobId, saveError);
            }
        } finally {
            synchronized (this) {
                busy = false;
                recovered = healthy;
                status.setActiveJob(null, 0);
                if (!healthy) status.disconnect();
            }
        }
    }

    @PreDestroy
    public void close() {
        stopping = true;
        worker.shutdownNow();
        try {
            if (!worker.awaitTermination(35, TimeUnit.SECONDS)) log.warn("Job worker did not terminate before shutdown deadline");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
