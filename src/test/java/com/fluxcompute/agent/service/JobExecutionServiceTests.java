package com.fluxcompute.agent.service;

import com.fluxcompute.agent.model.Allocation;
import com.fluxcompute.agent.model.ExecutionResult;
import java.nio.file.Path;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class JobExecutionServiceTests {
    NodeRegistrationService registration;
    AgentStatusService status;
    JobStore store;
    WorkloadDownloadService downloads;
    DockerExecutionService docker;
    JobResultUploadService results;
    JobExecutionService jobs;
    @BeforeEach void setup() throws Exception {
        registration = mock(NodeRegistrationService.class);
        status = mock(AgentStatusService.class);
        store = mock(JobStore.class);
        downloads = mock(WorkloadDownloadService.class);
        docker = mock(DockerExecutionService.class);
        results = mock(JobResultUploadService.class);
        jobs = new JobExecutionService(registration, status, store, downloads, docker, results);
        when(store.claim(anyLong(), anyLong())).thenReturn(true);
        when(status.isConnected()).thenReturn(true);
        when(registration.currentAllocation()).thenReturn(new Allocation(50, 0, 4_000_000_000L, System.nanoTime(), 0));
        when(downloads.downloadWorkload(anyLong(), anyLong(), any())).thenReturn(Path.of("archive.zip"));
        when(downloads.extractWorkload(any(), anyLong(), any())).thenReturn(Path.of("workspace"));
        jobs.recoverBeforeConnect();
    }
    @AfterEach void close() { jobs.close(); }
    @Test void busyAgentRejectsAnotherJobAndReductionCancelsActiveJob() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        when(docker.execute(anyLong(), any(), anyLong(), any())).thenAnswer(invocation -> {
            BooleanSupplier allowed = invocation.getArgument(3);
            entered.countDown();
            assertTrue(finish.await(2, TimeUnit.SECONDS));
            assertFalse(allowed.getAsBoolean());
            return ExecutionResult.failed("cancelled");
        });
        jobs.submit(1, 99);
        assertTrue(entered.await(2, TimeUnit.SECONDS));
        jobs.submit(2, 100);
        verify(results).saveResult(eq(2L), argThat(result -> result.status().equals("FAILED")));
        when(registration.currentAllocation()).thenReturn(new Allocation(25, 0, 2_000_000_000L, System.nanoTime(), 1));
        finish.countDown();
        verify(results, timeout(2000)).saveResult(eq(1L), argThat(result -> result.status().equals("FAILED")));
        verify(docker, times(1)).execute(anyLong(), any(), anyLong(), any());
    }
    @Test void duplicateJobNeverStartsASecondExecution() throws Exception {
        when(store.claim(1, 99)).thenReturn(false);
        jobs.submit(1, 99);
        verifyNoInteractions(downloads);
    }
    @Test void disconnectedAgentDoesNotDownload() throws Exception {
        when(status.isConnected()).thenReturn(false);
        jobs.submit(1, 99);
        verify(results).saveResult(eq(1L), argThat(result -> result.status().equals("FAILED")));
        verifyNoInteractions(downloads);
    }
    @Test void preparationFailureIsSavedAsFailure() throws Exception {
        when(downloads.downloadWorkload(anyLong(), anyLong(), any())).thenThrow(new java.io.IOException("download failed"));
        jobs.submit(1, 99);
        verify(results, timeout(2000)).saveResult(eq(1L), argThat(result -> result.status().equals("FAILED") && result.exitCode() == -1));
    }
    @Test void successfulResultUsesContainerExitCodeRatherThanWorkloadId() throws Exception {
        when(docker.execute(anyLong(), any(), anyLong(), any())).thenReturn(new ExecutionResult("COMPLETED", 0, "done"));
        jobs.submit(1, 99);
        verify(results, timeout(2000)).saveResult(eq(1L), argThat(result -> result.exitCode() == 0 && result.status().equals("COMPLETED")));
    }
}
