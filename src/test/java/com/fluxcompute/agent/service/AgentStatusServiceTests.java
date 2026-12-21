package com.fluxcompute.agent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fluxcompute.agent.config.AgentProperties;
import com.fluxcompute.agent.model.GpuInfo;
import com.fluxcompute.agent.model.ResourceInfo;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentStatusServiceTests {
    @Test void preservesFlatMetricsAndReportsUnsupportedGpuExecution() throws Exception {
        var resources = mock(ResourceMonitoringService.class);
        var registration = mock(NodeRegistrationService.class);
        var info = new ResourceInfo();
        info.setCpuUsage(14.5);
        info.setTotalMemory(16432951296L);
        info.setGpuAvailable(true);
        info.setGpus(List.of(new GpuInfo(0, "GPU-123", "GPU", 6144, 5818, 8, 0, true)));
        when(resources.getCurrentResources()).thenReturn(info);
        var status = new AgentStatusService(resources, registration, new AgentProperties());
        var session = mock(WebSocketSession.class);
        when(session.isOpen()).thenReturn(true);
        status.setSession(session);
        status.report();
        var message = ArgumentCaptor.forClass(TextMessage.class);
        verify(session).sendMessage(message.capture());
        var json = new ObjectMapper().readTree(message.getValue().getPayload());
        assertEquals("RESOURCE_STATUS", json.path("type").asText());
        assertEquals(14.5, json.path("cpuUsage").doubleValue());
        assertEquals(16432951296L, json.path("totalMemory").longValue());
        assertEquals(5818, json.path("gpus").get(0).path("freeVramMb").longValue());
        assertFalse(json.has("cpuResources"));
        assertFalse(json.path("agentState").path("gpuExecutionSupported").asBoolean());
    }
    @Test void oldSessionCloseDoesNotClearReplacement() {
        var resources = mock(ResourceMonitoringService.class);
        var registration = mock(NodeRegistrationService.class);
        var status = new AgentStatusService(resources, registration, new AgentProperties());
        var old = mock(WebSocketSession.class);
        var current = mock(WebSocketSession.class);
        when(current.isOpen()).thenReturn(true);
        status.setSession(old);
        status.setSession(current);
        status.clearSession(old);
        assertTrue(status.isConnected());
        verify(registration, never()).invalidate();
        status.clearSession(current);
        assertFalse(status.isConnected());
        verify(registration).invalidate();
    }
}
