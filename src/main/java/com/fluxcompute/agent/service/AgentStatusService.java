package com.fluxcompute.agent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fluxcompute.agent.config.AgentProperties;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

@Component
public class AgentStatusService {
    private static final Logger log = LoggerFactory.getLogger(AgentStatusService.class);
    private final ResourceMonitoringService resources;
    private final NodeRegistrationService registration;
    private final AgentProperties properties;
    private final ObjectMapper mapper = new ObjectMapper();
    private volatile WebSocketSession session;
    private volatile Long activeJobId;
    private volatile long activeCpuNanos;

    public AgentStatusService(ResourceMonitoringService resources, NodeRegistrationService registration,
                              AgentProperties properties) {
        this.resources = resources;
        this.registration = registration;
        this.properties = properties;
    }

    @Scheduled(fixedDelayString = "${fluxcompute.agent.heartbeat-ms:3000}")
    public void report() {
        if (!properties.isEnabled() || !isConnected()) return;
        WebSocketSession current = session;
        try {
            ObjectNode payload = mapper.valueToTree(resources.getCurrentResources());
            payload.put("type", "RESOURCE_STATUS");
            // Optional extension: the current server ignores this object. Existing flat metrics stay unchanged.
            ObjectNode state = payload.putObject("agentState");
            state.put("gpuExecutionSupported", false);
            state.put("nvidiaRuntimeConfigured", resources.isNvidiaRuntimeConfigured());
            state.put("gpuPercentageEnforced", false);
            state.put("executionMode", "CPU_ONLY");
            state.put("activeCpuNanos", activeCpuNanos);
            if (activeJobId != null) state.put("activeJobId", activeJobId);
            var allocation = registration.currentAllocation();
            state.put("allocationFresh", allocation != null);
            if (allocation != null) {
                state.put("cpuAllocationPercentage", allocation.cpuPercentage());
                state.put("gpuAllocationPercentage", allocation.gpuPercentage());
                state.put("cpuBudgetNanos", allocation.cpuNanos());
            }
            synchronized (current) {
                if (current == session && current.isOpen()) {
                    current.sendMessage(new TextMessage(mapper.writeValueAsString(payload)));
                }
            }
        } catch (Exception e) {
            log.warn("Resource report failed ({})", e.getClass().getSimpleName());
            disconnect(current);
        }
    }

    public boolean isConnected() {
        WebSocketSession current = session;
        return current != null && current.isOpen();
    }

    public boolean isCurrentSession(WebSocketSession candidate) {
        return candidate == session && candidate.isOpen();
    }

    public synchronized void setSession(WebSocketSession connected) { session = connected; }

    public synchronized void clearSession(WebSocketSession closed) {
        if (session == closed) {
            session = null;
            registration.invalidate();
        }
    }

    public void disconnect(WebSocketSession current) {
        if (current == null) return;
        clearSession(current);
        try { current.close(); } catch (IOException e) { log.debug("Session close failed", e); }
    }

    public void disconnect() { disconnect(session); }

    public void setActiveJob(Long jobId, long cpuNanos) {
        activeJobId = jobId;
        activeCpuNanos = cpuNanos;
    }
}
