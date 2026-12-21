package com.fluxcompute.agent.service;

import org.junit.jupiter.api.Test;
import org.springframework.web.socket.*;
import static org.mockito.Mockito.*;

class AgentMessageHandlerTests {
    @Test void acceptsOnlyPositiveIntegralIdsFromCurrentSession() throws Exception {
        var jobs = mock(JobExecutionService.class);
        var status = mock(AgentStatusService.class);
        var session = mock(WebSocketSession.class);
        when(status.isCurrentSession(session)).thenReturn(true);
        var handler = new AgentMessageHandler(jobs, status);
        handler.handleTextMessage(session, new TextMessage("{\"type\":\"RUN_JOB\",\"jobId\":2,\"workloadId\":99}"));
        verify(jobs).submit(2, 99);
        handler.handleTextMessage(session, new TextMessage("{\"type\":\"RUN_JOB\",\"jobId\":2.5,\"workloadId\":99}"));
        handler.handleTextMessage(session, new TextMessage("{\"type\":\"RUN_JOB\",\"jobId\":-1,\"workloadId\":99}"));
        verifyNoMoreInteractions(jobs);
    }
    @Test void unknownGpuContractIsRejectedInsteadOfRunningAsCpu() throws Exception {
        var jobs = mock(JobExecutionService.class);
        var status = mock(AgentStatusService.class);
        var session = mock(WebSocketSession.class);
        when(status.isCurrentSession(session)).thenReturn(true);
        var handler = new AgentMessageHandler(jobs, status);
        handler.handleTextMessage(session, new TextMessage("{\"type\":\"RUN_JOB\",\"jobId\":2,\"workloadId\":99,\"gpuRequired\":true}"));
        verify(jobs).reject(eq(2L), eq(99L), contains("gpuRequired"));
        verify(jobs, never()).submit(anyLong(), anyLong());
    }
    @Test void disconnectClearsSessionRatherThanRegisteringItAgain() {
        var jobs = mock(JobExecutionService.class);
        var status = mock(AgentStatusService.class);
        var session = mock(WebSocketSession.class);
        new AgentMessageHandler(jobs, status).afterConnectionClosed(session, CloseStatus.NORMAL);
        verify(status).clearSession(session);
        verify(status, never()).setSession(any());
    }
}
