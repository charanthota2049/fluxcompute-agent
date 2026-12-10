package com.fluxcompute.agent.model;

import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.Setter;
import lombok.ToString;

@AllArgsConstructor
@Getter
@Setter
@ToString
public class GpuInfo {
    private final int index;
    private final String uuid;
    private final String name;
    private final long totalVramMb;
    private final long freeVramMb;
    private final long usedVramMb;
    private final int gpuUtilizationPct;
    private final boolean idle;
}