package com.fluxcompute.agent.service;

import com.fluxcompute.agent.config.AgentProperties;
import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.command.CreateContainerCmd;
import com.github.dockerjava.api.command.CreateContainerResponse;
import com.github.dockerjava.api.command.LogContainerCmd;
import com.github.dockerjava.api.model.HostConfig;
import java.nio.file.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DockerExecutionServiceTests {
    @TempDir Path temp;
    DockerClient docker;
    AgentProperties properties;
    DockerExecutionService execution;
    CreateContainerCmd create;
    Path workspace;
    @BeforeEach void setup() throws Exception {
        docker = mock(DockerClient.class, RETURNS_DEEP_STUBS);
        properties = new AgentProperties();
        var registration = mock(NodeRegistrationService.class);
        when(registration.getNodeId()).thenReturn(7L);
        when(registration.getBaseUrl()).thenReturn("http://server");
        execution = new DockerExecutionService(docker, properties, registration);
        workspace = Files.createDirectory(temp.resolve("workspace"));
        Files.writeString(workspace.resolve("train.py"), "print('ok')");
        Files.createDirectory(temp.resolve("output"));
        when(docker.infoCmd().exec().getOsType()).thenReturn("linux");
        when(docker.infoCmd().exec().getCpuCfsQuota()).thenReturn(true);
        when(docker.infoCmd().exec().getMemoryLimit()).thenReturn(true);
        create = mock(CreateContainerCmd.class, RETURNS_SELF);
        when(docker.createContainerCmd(anyString())).thenReturn(create);
        var response = new CreateContainerResponse();
        response.setId("container");
        when(create.exec()).thenReturn(response);
        when(docker.inspectContainerCmd("container").exec().getState().getRunning()).thenReturn(false);
        when(docker.inspectContainerCmd("container").exec().getState().getExitCodeLong()).thenReturn(0L);
        var logs = mock(LogContainerCmd.class, RETURNS_SELF);
        when(docker.logContainerCmd("container")).thenReturn(logs);
        doAnswer(invocation -> {
            ResultCallback<?> callback = invocation.getArgument(0);
            callback.onComplete();
            return callback;
        }).when(logs).exec(any());
    }
    @Test void appliesProviderCpuBudgetAndReportsActualExitCode() {
        when(docker.inspectContainerCmd("container").exec().getState().getExitCodeLong()).thenReturn(7L);
        var result = execution.execute(1, workspace, 4_000_000_000L, () -> true);
        assertEquals("FAILED", result.status());
        assertEquals(7, result.exitCode());
        var host = ArgumentCaptor.forClass(HostConfig.class);
        verify(create).withHostConfig(host.capture());
        assertEquals(4_000_000_000L, host.getValue().getNanoCPUs());
        assertEquals("none", host.getValue().getNetworkMode());
        assertNull(host.getValue().getDeviceRequests());
        verify(docker.removeContainerCmd("container").withForce(true)).exec();
    }
    @Test void successfulExecutionReportsZero() {
        var result = execution.execute(1, workspace, 1_000_000_000L, () -> true);
        assertEquals("COMPLETED", result.status());
        assertEquals(0, result.exitCode());
    }
    @Test void zeroAllocationNeverCreatesContainer() {
        var result = execution.execute(1, workspace, 0, () -> true);
        assertEquals("FAILED", result.status());
        verify(create, never()).exec();
    }
    @Test void timeoutKillsAndRemovesContainer() {
        properties.setJobTimeout(java.time.Duration.ofNanos(1));
        var result = execution.execute(1, workspace, 1_000_000_000L, () -> true);
        assertEquals("FAILED", result.status());
        assertTrue(result.logs().contains("timeout"));
        verify(docker.killContainerCmd("container")).exec();
        verify(docker.removeContainerCmd("container").withForce(true)).exec();
    }
    @Test void disabledQuotaSupportFailsClosed() {
        when(docker.infoCmd().exec().getCpuCfsQuota()).thenReturn(false);
        assertEquals("FAILED", execution.execute(1, workspace, 1_000_000_000L, () -> true).status());
        verify(create, never()).exec();
    }
}
