package com.fluxcompute.agent.service;

import com.fluxcompute.agent.config.AgentProperties;
import java.io.*;
import java.nio.file.*;
import java.util.zip.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.client.RestClient;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorkloadDownloadServiceTests {
    @TempDir Path temp;
    AgentProperties properties;
    WorkloadDownloadService downloads;
    Path directory;
    @BeforeEach void setUp() throws Exception {
        properties = new AgentProperties();
        var store = mock(JobStore.class);
        directory = Files.createDirectory(temp.resolve("job"));
        when(store.directory(1)).thenReturn(directory);
        downloads = new WorkloadDownloadService(RestClient.create(), properties, store);
    }
    Path archive(String name, String contents) throws Exception {
        Path file = temp.resolve("input.zip");
        try (var zip = new ZipOutputStream(Files.newOutputStream(file))) {
            zip.putNextEntry(new ZipEntry(name));
            zip.write(contents.getBytes());
            zip.closeEntry();
        }
        return file;
    }
    @Test void extractsRootEntrypointIntoFreshWorkspace() throws Exception {
        Path workspace = downloads.extractWorkload(archive("train.py", "print('ok')"), 1, () -> true);
        assertTrue(Files.exists(workspace.resolve("train.py")));
        assertTrue(Files.isDirectory(directory.resolve("output")));
    }
    @Test void rejectsTraversal() throws Exception {
        Path zip = archive("../outside.py", "bad");
        assertThrows(IOException.class, () -> downloads.extractWorkload(zip, 1, () -> true));
        assertFalse(Files.exists(directory.resolve("outside.py")));
    }
    @Test void rejectsExpandedSizeOverLimit() throws Exception {
        properties.setMaxExtractedBytes(3);
        Path zip = archive("train.py", "123456");
        assertThrows(IOException.class, () -> downloads.extractWorkload(zip, 1, () -> true));
    }
    @Test void cancelsCopyAndRejectsOversizedDownload() {
        assertThrows(IOException.class, () -> WorkloadDownloadService.copyBounded(
                new ByteArrayInputStream(new byte[10]), new ByteArrayOutputStream(), 5, () -> true));
        assertThrows(IOException.class, () -> WorkloadDownloadService.copyBounded(
                new ByteArrayInputStream(new byte[10]), new ByteArrayOutputStream(), 20, () -> false));
    }
    @Test void downloadIncludesAuthenticatedNodeAndJobAssignment() throws Exception {
        var store = mock(JobStore.class);
        when(store.directory(1)).thenReturn(directory);
        when(store.nodeId()).thenReturn(7L);
        var builder = RestClient.builder().baseUrl("http://server")
                .defaultHeader("Authorization", "Bearer test-token");
        var server = org.springframework.test.web.client.MockRestServiceServer.bindTo(builder).build();
        server.expect(org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo("http://server/api/workloads/99/download?jobId=1"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.header("Authorization", "Bearer test-token"))
                .andExpect(org.springframework.test.web.client.match.MockRestRequestMatchers.header("X-FluxCompute-Node-Id", "7"))
                .andRespond(org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess(
                        new byte[]{1, 2, 3}, org.springframework.http.MediaType.APPLICATION_OCTET_STREAM));
        var service = new WorkloadDownloadService(builder.build(), properties, store);
        assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(service.downloadWorkload(99, 1, () -> true)));
        server.verify();
    }
}
