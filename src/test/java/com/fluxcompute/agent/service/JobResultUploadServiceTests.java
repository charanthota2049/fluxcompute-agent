package com.fluxcompute.agent.service;

import com.fluxcompute.agent.config.AgentProperties;
import com.fluxcompute.agent.model.ExecutionResult;
import java.nio.file.*;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

class JobResultUploadServiceTests {
    @TempDir Path temp;
    AgentProperties properties;
    JobStore store;
    JobResultUploadService uploads;
    MockRestServiceServer server;
    Path jobDirectory;
    @BeforeEach void setup() {
        properties = new AgentProperties();
        properties.setStateDirectory(temp.resolve("state"));
        properties.setWorkloadsDirectory(temp.resolve("work"));
        var registration = mock(NodeRegistrationService.class);
        when(registration.getNodeId()).thenReturn(7L);
        store = new JobStore(properties, registration);
        var builder = RestClient.builder().baseUrl("http://server");
        server = MockRestServiceServer.bindTo(builder).build();
        uploads = new JobResultUploadService(builder.build(), properties, store, registration);
        jobDirectory = store.directory(1);
    }
    @Test void reportsFailureBeforeOutputExistsWithValidEmptyZip() throws Exception {
        store.claim(1, 99);
        uploads.saveResult(1, ExecutionResult.failed("download failed"));
        server.expect(requestTo("http://server/api/jobs/1/result")).andExpect(method(HttpMethod.POST))
                .andExpect(header("X-FluxCompute-Node-Id", "7"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\r\n\r\n-1\r\n")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("FAILED")))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        uploads.retryPending();
        assertEquals("UPLOADED", store.list().getFirst().state());
        try (ZipFile zip = new ZipFile(jobDirectory.resolve("artifacts.zip").toFile())) {
            assertEquals(0, zip.size());
        }
        server.verify();
    }
    @Test void retainsPendingResultAndRetriesWithoutRerunningJob() throws Exception {
        assertTrue(store.claim(1, 99));
        uploads.saveResult(1, new ExecutionResult("COMPLETED", 0, "done"));
        server.expect(requestTo("http://server/api/jobs/1/result")).andRespond(withServerError());
        server.expect(requestTo("http://server/api/jobs/1/result")).andRespond(withSuccess());
        uploads.retryPending();
        assertEquals("PENDING", store.list().getFirst().state());
        assertFalse(store.claim(1, 99));
        uploads.retryPending();
        assertEquals("UPLOADED", store.list().getFirst().state());
        server.verify();
    }
    @Test void rejectsSymlinkArtifactAndDoesNotIncludeItsTarget() throws Exception {
        Files.createDirectories(jobDirectory.resolve("output"));
        Path secret = Files.writeString(temp.resolve("secret"), "private");
        Files.createSymbolicLink(jobDirectory.resolve("output/link"), secret);
        assertThrows(java.io.IOException.class, () -> uploads.createZip(jobDirectory.resolve("output"), jobDirectory.resolve("artifacts.zip")));
        assertFalse(Files.exists(jobDirectory.resolve("artifacts.zip")));
    }
    @Test void oversizedArtifactsBecomeReportedFailureInsteadOfEndlessPackagingRetries() throws Exception {
        store.claim(1, 99);
        Files.createDirectories(jobDirectory.resolve("output"));
        Files.writeString(jobDirectory.resolve("output/large"), "123456789");
        properties.setMaxArtifactBytes(3);
        uploads.saveResult(1, new ExecutionResult("COMPLETED", 0, "done"));
        server.expect(requestTo("http://server/api/jobs/1/result"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("FAILED")))
                .andRespond(withSuccess());
        uploads.retryPending();
        assertEquals("FAILED", store.list().getFirst().result().status());
        assertEquals("UPLOADED", store.list().getFirst().state());
    }
    @Test void restartMarksInterruptedJobsFailedAndRetainsDuplicateProtection() throws Exception {
        store.claim(1, 99);
        store.recoverInterrupted();
        assertEquals("FAILED", store.list().getFirst().result().status());
        assertFalse(store.claim(1, 99));
    }
}
