package com.fluxcompute.agent;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import static org.junit.jupiter.api.Assertions.assertEquals;

@SpringBootTest(properties = {"fluxcompute.agent.enabled=false", "FLUXCOMPUTE_SERVER_HOST=192.0.2.10"})
class AgentApplicationTests {
    @Autowired
    private Environment environment;

	@Test
	void contextLoads() {
		assertEquals("http://192.0.2.10:8080", environment.getProperty("fluxcompute.server.base-url"));
	}

}
