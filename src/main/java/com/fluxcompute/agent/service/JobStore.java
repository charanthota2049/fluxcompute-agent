package com.fluxcompute.agent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fluxcompute.agent.config.AgentProperties;
import com.fluxcompute.agent.model.ExecutionResult;
import java.io.IOException;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class JobStore {
    public record Job(long jobId, long workloadId, String state, ExecutionResult result) { }
    private final AgentProperties properties;
    private final NodeRegistrationService registration;
    private final ObjectMapper mapper = new ObjectMapper();

    public JobStore(AgentProperties properties, NodeRegistrationService registration) {
        this.properties = properties;
        this.registration = registration;
    }

    public Path directory(long jobId) {
        if (jobId <= 0 || registration.getNodeId() == null) throw new IllegalStateException("Job/node ID missing");
        return properties.getWorkloadsDirectory().toAbsolutePath().normalize()
                .resolve("nodes").resolve(registration.getNodeId().toString()).resolve("jobs").resolve(Long.toString(jobId));
    }

    public Long nodeId() { return registration.getNodeId(); }

    private Path recordPath(long jobId) {
        if (jobId <= 0) throw new IllegalArgumentException("Job ID must be positive");
        return properties.getStateDirectory().resolve("jobs").resolve(jobId + ".json");
    }

    public synchronized boolean claim(long jobId, long workloadId) throws IOException {
        if (Files.exists(recordPath(jobId))) return false;
        // Existing output with no ledger is ambiguous: never execute into stale files.
        if (Files.exists(directory(jobId))) throw new IOException("Job directory already exists without a ledger");
        save(new Job(jobId, workloadId, "RUNNING", null));
        return true;
    }

    public synchronized void finish(long jobId, ExecutionResult result) throws IOException {
        Job previous = mapper.readValue(recordPath(jobId).toFile(), Job.class);
        save(new Job(jobId, previous.workloadId(), "PENDING", result));
    }

    public synchronized void uploaded(Job job) throws IOException {
        Job current = mapper.readValue(recordPath(job.jobId()).toFile(), Job.class);
        save(new Job(current.jobId(), current.workloadId(), "UPLOADED", current.result()));
    }

    public synchronized List<Job> list() throws IOException {
        Path root = properties.getStateDirectory().resolve("jobs");
        if (!Files.isDirectory(root)) return List.of();
        List<Job> jobs = new ArrayList<>();
        try (var files = Files.newDirectoryStream(root, "*.json")) {
            for (Path file : files) jobs.add(mapper.readValue(file.toFile(), Job.class));
        }
        return jobs;
    }

    public synchronized void recoverInterrupted() throws IOException {
        for (Job job : list()) {
            if ("RUNNING".equals(job.state())) {
                finish(job.jobId(), ExecutionResult.failed("Agent restarted before a terminal result was saved; job was not rerun"));
            }
        }
    }

    private void save(Job job) throws IOException {
        AtomicFiles.write(recordPath(job.jobId()), mapper.writeValueAsBytes(job));
    }
}
