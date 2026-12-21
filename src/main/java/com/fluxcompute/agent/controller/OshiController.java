package com.fluxcompute.agent.controller;

import com.fluxcompute.agent.model.ResourceInfo;
import com.fluxcompute.agent.service.ResourceMonitoringService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Read-only local diagnostics. Workloads arrive only through the outbound server connection. */
@RestController
public class OshiController {
    private final ResourceMonitoringService resources;

    public OshiController(ResourceMonitoringService resources) { this.resources = resources; }

    @GetMapping("/")
    public ResourceInfo getCurrentResources() { return resources.getCurrentResources(); }
}
