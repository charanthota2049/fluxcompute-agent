package com.fluxcompute.agent.model;

import java.util.*;
import lombok.*;

@Getter
@Setter
@AllArgsConstructor
@NoArgsConstructor
@ToString 
public class ResourceInfo {

    private double cpuUsage;

    private long totalMemory;

    private long availableMemory;

    private double memoryUsage;

    private long totalStorage;

    private long freeStorage;

    private boolean gpuAvailable;

    private List<GpuInfo> gpus = List.of();

    // private long usedStorage;
}