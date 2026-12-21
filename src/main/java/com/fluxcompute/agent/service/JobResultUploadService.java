package com.fluxcompute.agent.service;

import com.fluxcompute.agent.config.AgentProperties;
import com.fluxcompute.agent.model.ExecutionResult;
import java.io.*;
import java.nio.file.*;
import java.util.zip.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;

@Service
public class JobResultUploadService {
    private static final Logger log = LoggerFactory.getLogger(JobResultUploadService.class);
    private final RestClient client;
    private final AgentProperties properties;
    private final JobStore store;
    private final NodeRegistrationService registration;

    public JobResultUploadService(RestClient client, AgentProperties properties, JobStore store,
                                  NodeRegistrationService registration) {
        this.client = client;
        this.properties = properties;
        this.store = store;
        this.registration = registration;
    }

    public void saveResult(long jobId, ExecutionResult result) throws IOException {
        // Save the execution outcome before packaging/uploading, so a network failure cannot lose it.
        store.finish(jobId, result);
    }

    @Scheduled(fixedDelayString = "${fluxcompute.agent.result-retry-ms:10000}")
    public void retryPending() {
        if (!properties.isEnabled() || registration.getNodeId() == null) return;
        try {
            for (var job : store.list()) {
                if (!"PENDING".equals(job.state())) continue;
                try {
                    upload(job);
                    store.uploaded(job);
                } catch (Exception e) {
                    log.warn("Result for job {} remains pending ({})", job.jobId(), e.getClass().getSimpleName());
                }
            }
        } catch (IOException e) {
            log.error("Cannot read pending job ledger", e);
        }
    }

    void upload(JobStore.Job job) throws IOException {
        Path directory = store.directory(job.jobId());
        Files.createDirectories(directory);
        Path zip = directory.resolve("artifacts.zip");
        ExecutionResult result = job.result();
        if (!Files.exists(zip)) {
            try {
                createZip(directory.resolve("output"), zip);
            } catch (IOException e) {
                // Oversized/unsafe/unreadable output must not prevent reporting a terminal failure.
                result = new ExecutionResult("FAILED", result.exitCode(),
                        boundedLogs(result.logs() + "\nArtifact collection failed: " + e.getMessage()));
                store.finish(job.jobId(), result);
                createEmptyZip(zip);
            }
        }
        var body = new LinkedMultiValueMap<String, Object>();
        body.add("status", result.status());
        body.add("exitCode", Long.toString(result.exitCode()));
        body.add("logs", boundedLogs(result.logs()));
        body.add("artifacts", new FileSystemResource(zip));
        client.post().uri("/api/jobs/{jobId}/result", job.jobId())
                .header("X-FluxCompute-Node-Id", registration.getNodeId().toString())
                .contentType(MediaType.MULTIPART_FORM_DATA).body(body).retrieve().toBodilessEntity();
    }

    static String boundedLogs(String logs) {
        if (logs == null) return "";
        return logs.substring(0, Math.min(logs.length(), 1_000_000));
    }

    private void createEmptyZip(Path target) throws IOException {
        // Even a ZIP with zero entries has a nonempty header, satisfying the existing multipart contract.
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) { }
        AtomicFiles.write(target, bytes.toByteArray());
    }

    void createZip(Path output, Path target) throws IOException {
        Path partial = target.resolveSibling("artifacts.zip.part");
        try {
            try (var zip = new ZipOutputStream(Files.newOutputStream(partial))) {
                if (Files.exists(output, LinkOption.NOFOLLOW_LINKS)) {
                    if (Files.isSymbolicLink(output)) throw new IOException("Symlink output directory rejected");
                    long remaining = properties.getMaxArtifactBytes();
                    int entries = 0;
                    try (var paths = Files.walk(output)) {
                        var iterator = paths.iterator();
                        while (iterator.hasNext()) {
                            Path file = iterator.next();
                            if (++entries > properties.getMaxArchiveEntries()) throw new IOException("Too many artifact entries");
                            if (Files.isSymbolicLink(file)) throw new IOException("Symlink artifact rejected");
                            if (Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)) continue;
                            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Non-regular artifact rejected");

                            zip.putNextEntry(new ZipEntry(output.relativize(file).toString().replace('\\', '/')));
                            try (InputStream input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                                remaining -= WorkloadDownloadService.copyBounded(input, zip, remaining, () -> true);
                            }
                            zip.closeEntry();
                        }
                    }
                }
            }
            if (Files.size(partial) > properties.getMaxArtifactBytes()) throw new IOException("Compressed artifact size exceeds limit");
            Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(partial);
        }
    }
}
