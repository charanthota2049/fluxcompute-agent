package com.fluxcompute.agent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.TextWebSocketHandler;

@Component
public class AgentMessageHandler extends TextWebSocketHandler {
    private static final Logger log = LoggerFactory.getLogger(AgentMessageHandler.class);
    private final JobExecutionService jobs;
    private final AgentStatusService status;
    private final ObjectMapper mapper = new ObjectMapper();

    public AgentMessageHandler(JobExecutionService jobs, AgentStatusService status) {
        this.jobs = jobs;
        this.status = status;
    }

    @Override
    public void handleTextMessage(WebSocketSession session, TextMessage message) {
        if (!status.isCurrentSession(session)) return;
        try {
            var json = mapper.readTree(message.getPayload());
            if (!"RUN_JOB".equals(json.path("type").asText())) return;
            long jobId = NodeRegistrationService.positiveId(json.path("jobId"));
            long workloadId = NodeRegistrationService.positiveId(json.path("workloadId"));
            // Only the existing CPU RUN_JOB schema is supported; do not silently ignore future GPU/limit fields.
            var fields = json.fieldNames();
            while (fields.hasNext()) {
                String field = fields.next();
                if (!java.util.Set.of("type", "jobId", "workloadId").contains(field)) {
                    jobs.reject(jobId, workloadId, "Unsupported RUN_JOB field: " + field);
                    return;
                }
            }
            jobs.submit(jobId, workloadId);
        } catch (Exception e) {
            log.warn("Rejected invalid job message ({})", e.getClass().getSimpleName());
        }
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        session.setTextMessageSizeLimit(16 * 1024);
        status.setSession(session);
        log.info("Connected to FluxCompute server");
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus closeStatus) {
        status.clearSession(session);
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        status.disconnect(session);
    }
}
