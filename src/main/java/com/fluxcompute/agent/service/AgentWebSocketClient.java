package com.fluxcompute.agent.service;

import com.fluxcompute.agent.config.AgentProperties;
import jakarta.annotation.PreDestroy;
import java.net.URI;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;

@Component
public class AgentWebSocketClient {
    private static final Logger log = LoggerFactory.getLogger(AgentWebSocketClient.class);
    private final AgentMessageHandler handler;
    private final NodeRegistrationService registration;
    private final AgentStatusService status;
    private final AgentProperties properties;
    private final JobExecutionService jobs;
    private long retryAtNanos;
    private long backoffSeconds = 1;
    private volatile boolean stopping;

    public AgentWebSocketClient(AgentMessageHandler handler, NodeRegistrationService registration,
                                AgentStatusService status, AgentProperties properties, JobExecutionService jobs) {
        this.handler = handler;
        this.registration = registration;
        this.status = status;
        this.properties = properties;
        this.jobs = jobs;
    }

    @Scheduled(fixedDelayString = "${fluxcompute.agent.allocation-refresh-ms:5000}")
    public void maintainConnection() {
        if (!properties.isEnabled() || stopping || (retryAtNanos != 0 && System.nanoTime() - retryAtNanos < 0)) return;
        try {
            if (registration.getNodeId() != null) jobs.recoverBeforeConnect();
            registration.refresh();
            jobs.recoverBeforeConnect();
            if (!status.isConnected()) {
                var headers = new WebSocketHttpHeaders();
                headers.setBearerAuth(properties.getToken());
                URI uri = websocketUri(registration.getBaseUrl(), registration.getNodeId());
                AtomicBoolean accepted = new AtomicBoolean(true);
                var attempt = new StandardWebSocketClient().execute(new TextWebSocketHandler() {
                    @Override public void afterConnectionEstablished(WebSocketSession connected) throws Exception {
                        synchronized (accepted) {
                            if (accepted.get() && !stopping) handler.afterConnectionEstablished(connected);
                            else connected.close();
                        }
                    }
                    @Override protected void handleTextMessage(WebSocketSession connected, TextMessage message) {
                        if (accepted.get() && !stopping) handler.handleTextMessage(connected, message);
                    }
                    @Override public void afterConnectionClosed(WebSocketSession connected, CloseStatus reason) {
                        handler.afterConnectionClosed(connected, reason);
                    }
                    @Override public void handleTransportError(WebSocketSession connected, Throwable error) {
                        handler.handleTransportError(connected, error);
                    }
                }, headers, uri);
                try {
                    WebSocketSession connected = attempt.get(15, TimeUnit.SECONDS);
                    if (stopping) status.disconnect(connected);
                } catch (Exception e) {
                    synchronized (accepted) { accepted.set(false); }
                    // Also close a connection that completes after the handshake deadline.
                    attempt.whenComplete((late, error) -> { if (late != null) status.disconnect(late); });
                    throw e;
                }
            }
            retryAtNanos = 0;
            backoffSeconds = 1;
        } catch (Exception e) {
            registration.invalidate();
            status.disconnect();
            retryAtNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(backoffSeconds);
            backoffSeconds = Math.min(60, backoffSeconds * 2);
            // Do not log HTTP response bodies or authentication headers.
            log.warn("Registration/allocation/connection unavailable ({}); retrying with backoff",
                    e.getClass().getSimpleName());
            if (e instanceof IllegalArgumentException || e instanceof IllegalStateException) {
                log.warn("Agent configuration: {}", e.getMessage());
            }
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
        }
    }

    static URI websocketUri(String baseUrl, long nodeId) {
        URI base = URI.create(baseUrl);
        String scheme = "https".equals(base.getScheme()) ? "wss" : "ws";
        return URI.create(scheme + "://" + base.getRawAuthority()
                + base.getRawPath().replaceAll("/+$", "") + "/ws/agent?nodeId=" + nodeId);
    }

    @PreDestroy
    public void close() {
        stopping = true;
        status.disconnect();
    }
}
