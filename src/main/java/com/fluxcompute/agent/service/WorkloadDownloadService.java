package com.fluxcompute.agent.service;

import com.fluxcompute.agent.config.AgentProperties;
import java.io.*;
import java.nio.file.*;
import java.util.function.BooleanSupplier;
import java.util.zip.*;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

@Service
public class WorkloadDownloadService {
    private final RestClient client;
    private final AgentProperties properties;
    private final JobStore store;

    public WorkloadDownloadService(RestClient client, AgentProperties properties, JobStore store) {
        this.client = client;
        this.properties = properties;
        this.store = store;
    }

    public Path downloadWorkload(long workloadId, long jobId, BooleanSupplier allowed) throws IOException {
        Path directory = store.directory(jobId);
        Files.createDirectories(directory);
        Path target = directory.resolve("workload.zip");
        Path partial = directory.resolve("workload.zip.part");
        try {
            client.get().uri("/api/workloads/{id}/download?jobId={jobId}", workloadId, jobId)
                    .header("X-FluxCompute-Node-Id", store.nodeId().toString())
                    .accept(MediaType.APPLICATION_OCTET_STREAM).exchange((request, response) -> {
                        if (!response.getStatusCode().is2xxSuccessful()) {
                            throw new IOException("Workload download returned HTTP " + response.getStatusCode().value());
                        }
                        try (OutputStream output = Files.newOutputStream(partial)) {
                            long bytes = copyBounded(response.getBody(), output, properties.getMaxDownloadBytes(), allowed);
                            if (bytes == 0) throw new IOException("Workload archive is empty");
                        }
                        return null;
                    });
            Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING);
            return target;
        } finally {
            Files.deleteIfExists(partial);
        }
    }

    public Path extractWorkload(Path archive, long jobId, BooleanSupplier allowed) throws IOException {
        Path directory = store.directory(jobId);
        Path workspace = directory.resolve("workspace");
        Path output = directory.resolve("output");
        // A fresh workspace is required, not an overlay over a previous attempt.
        Files.createDirectory(workspace);
        Files.createDirectory(output);
        long remaining = properties.getMaxExtractedBytes();
        int entries = 0;
        try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(archive))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (++entries > properties.getMaxArchiveEntries()) throw new IOException("Too many ZIP entries");
                Path target = workspace.resolve(entry.getName()).normalize();
                if (!target.startsWith(workspace) || target.equals(workspace) || entry.getName().contains("\\")) {
                    throw new IOException("Unsafe ZIP entry");
                }
                if (entry.isDirectory()) {
                    Files.createDirectories(target);
                } else {
                    Files.createDirectories(target.getParent());
                    try (OutputStream out = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW)) {
                        remaining -= copyBounded(zip, out, remaining, allowed);
                    }
                }
                zip.closeEntry();
            }
        }
        if (!Files.isRegularFile(workspace.resolve("train.py"), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Workload ZIP root must contain train.py");
        }
        return workspace;
    }

    static long copyBounded(InputStream input, OutputStream output, long limit, BooleanSupplier allowed) throws IOException {
        byte[] buffer = new byte[8192];
        long total = 0;
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (Thread.currentThread().isInterrupted() || !allowed.getAsBoolean()) throw new IOException("Job cancelled");
            total += count;
            if (total > limit) throw new IOException("File size limit exceeded");
            output.write(buffer, 0, count);
        }
        return total;
    }
}
