package com.fluxcompute.agent.service;

import com.fluxcompute.agent.config.AgentProperties;
import com.fluxcompute.agent.model.ResourceInfo;
import java.nio.file.*;
import java.time.Duration;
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

class NodeRegistrationServiceTests {
    @TempDir Path temp;
    AgentProperties properties;
    ResourceMonitoringService resources;
    MockRestServiceServer server;
    NodeRegistrationService registration;

    @BeforeEach void setUp() {
        properties = new AgentProperties();
        properties.setStateDirectory(temp);
        properties.setToken("test-token");
        properties.setNodeId(7L);
        resources = mock(ResourceMonitoringService.class);
        when(resources.getLogicalCpuCount()).thenReturn(8);
        var info = new ResourceInfo();
        info.setTotalStorage(1000);
        info.setFreeStorage(500);
        when(resources.getCurrentResources()).thenReturn(info);
        var builder = RestClient.builder().baseUrl("http://server")
                .defaultHeader("Authorization", "Bearer test-token");
        server = MockRestServiceServer.bindTo(builder).build();
        registration = new NodeRegistrationService(builder.build(), properties, resources, "http://server");
    }
    @AfterEach void close() throws Exception { registration.close(); }

    String node(double cpu) {
        return "{\"id\":7,\"cpuAllocationPercentage\":" + cpu
                + ",\"gpuAllocationPercentage\":0,\"totalCpuCores\":8,\"gpuAvailable\":false}";
    }
    void expectNode(double cpu) {
        server.expect(requestTo("http://server/api/auth/nodes/7"))
                .andExpect(header("Authorization", "Bearer test-token"))
                .andRespond(withSuccess(node(cpu), MediaType.APPLICATION_JSON));
    }
    @Test void persistsIdentityAndLoadsAllocationWithoutOverwritingServerSettings() throws Exception {
        registration.initialize();
        expectNode(50);
        registration.refresh();
        assertEquals(4_000_000_000L, registration.currentAllocation().cpuNanos());
        assertTrue(Files.readString(temp.resolve("identity.json")).contains("7"));
        assertFalse(Files.readString(temp.resolve("identity.json")).contains("test-token"));
        server.verify();
    }
    @Test void registersHardwareWithProviderChoices() throws Exception {
        properties.setNodeId(null);
        properties.setRegister(true);
        properties.setHostAddress("192.168.1.10");
        properties.setCpuAllocationPercentage(50);
        registration.initialize();
        server.expect(requestTo("http://server/api/auth/nodes")).andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer test-token"))
                .andExpect(jsonPath("$.totalCpuCores").value(8))
                .andExpect(jsonPath("$.availableStorage").value(500))
                .andExpect(jsonPath("$.cpuAllocationPercentage").value(50.0))
                .andExpect(jsonPath("$.providerId").doesNotExist())
                .andRespond(withSuccess("{\"id\":7}", MediaType.APPLICATION_JSON));
        expectNode(50);
        registration.refresh();
        assertEquals(7L, registration.getNodeId());
        assertFalse(Files.exists(temp.resolve("registration-pending")));
        server.verify();
    }
    @Test void reductionsInvalidateAlreadyAdmittedJobsEvenIfAllocationIncreasesAgain() throws Exception {
        registration.initialize();
        expectNode(50); expectNode(25); expectNode(75);
        registration.refresh();
        long original = registration.currentAllocation().restrictionVersion();
        registration.refresh();
        assertTrue(registration.currentAllocation().restrictionVersion() > original);
        registration.refresh();
        assertTrue(registration.currentAllocation().restrictionVersion() > original);
        server.verify();
    }
    @Test void failedRefreshAndStaleSettingsFailClosed() throws Exception {
        registration.initialize();
        expectNode(50);
        server.expect(requestTo("http://server/api/auth/nodes/7")).andRespond(withUnauthorizedRequest());
        registration.refresh();
        properties.setAllocationMaxAge(Duration.ZERO);
        assertNull(registration.currentAllocation());
        assertThrows(Exception.class, registration::refresh);
        assertNull(registration.currentAllocation());
    }
    @Test void invalidServerAllocationIsRejected() throws Exception {
        registration.initialize();
        expectNode(101);
        assertThrows(IllegalArgumentException.class, registration::refresh);
        assertNull(registration.currentAllocation());
    }
    @Test void doesNotRepeatAnAmbiguousRegistrationPost() throws Exception {
        properties.setNodeId(null); properties.setRegister(true); properties.setHostAddress("host");
        registration.initialize();
        server.expect(requestTo("http://server/api/auth/nodes")).andRespond(withServerError());
        assertThrows(Exception.class, registration::refresh);
        assertThrows(IllegalStateException.class, registration::refresh);
        assertTrue(Files.exists(temp.resolve("registration-pending")));
        server.verify();
    }
    @Test void websocketUriUsesConfiguredServerAndIdentity() {
        assertEquals("ws://192.168.1.10:9090/ws/agent?nodeId=7",
                AgentWebSocketClient.websocketUri("http://192.168.1.10:9090", 7).toString());
        assertEquals("wss://example.com/backend/ws/agent?nodeId=7",
                AgentWebSocketClient.websocketUri("https://example.com/backend/", 7).toString());
    }
    @Test void missingBackendHostGivesConfigurationInstructions() {
        var unconfigured = new NodeRegistrationService(RestClient.create(), properties, resources, "http://:8080");
        var error = assertThrows(IllegalArgumentException.class, unconfigured::initialize);
        assertTrue(error.getMessage().contains("FLUXCOMPUTE_SERVER_HOST"));
    }
}
