package com.fluxcompute.agent.service;

import org.springframework.stereotype.Service;

import com.fluxcompute.agent.model.GpuInfo;
import com.fluxcompute.agent.model.ResourceInfo;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;

import oshi.SystemInfo;
import oshi.hardware.CentralProcessor;
import oshi.hardware.GlobalMemory;
import oshi.software.os.OSFileStore;

@Service
public class ResourceMonitoringService{
    private final SystemInfo systemInfo;
    private static final long MIN_IDLE_VRAM_MB = 2048L;
    private static final int MAX_IDLE_UTIL_PCT = 20;

    public ResourceMonitoringService(SystemInfo systemInfo){
        this.systemInfo = systemInfo;
    }

    public ResourceInfo getCurrentResources()throws Exception{
            ResourceInfo info = new ResourceInfo();
            CentralProcessor processor = systemInfo.getHardware().getProcessor();
            long[] oldTicks =
                    processor.getSystemCpuLoadTicks();
    
            Thread.sleep(1000);
    
            double cpuUsage =
                    processor.getSystemCpuLoadBetweenTicks(oldTicks)
                            * 100;
    
            info.setCpuUsage(cpuUsage);
    
            GlobalMemory memory =
                    systemInfo.getHardware().getMemory();
    
            long total =
                    memory.getTotal();
    
            long available =
                    memory.getAvailable();
    
            info.setTotalMemory(total);
            info.setAvailableMemory(available);
    
            double memoryUsage =
                    ((double) (total - available) / total) * 100;
    
            info.setMemoryUsage(memoryUsage);

            List<OSFileStore>   fileStores = systemInfo.getOperatingSystem().getFileSystem().getFileStores();

            long totalStorage=0,freeStorage=0;
            for(OSFileStore fileStore:fileStores){
                totalStorage += fileStore.getTotalSpace();
                freeStorage += fileStore.getFreeSpace();
            }

            info.setTotalStorage(totalStorage);
            info.setFreeStorage(freeStorage);

            List<GpuInfo> gpus = getGpuInfo();
            info.setGpus(gpus);
            info.setGpuAvailable(!gpus.isEmpty());

            return info;
    }
    
    private List<GpuInfo> getGpuInfo(){
        if(!hasNvidiaDockerRuntime()){
            return List.of();        
        }
        
        ProcessBuilder pb = new ProcessBuilder(
                "nvidia-smi",
                "--query-gpu=index,uuid,name,memory.total,memory.free,memory.used,utilization.gpu",
                "--format=csv,noheader,nounits"
        );
        
        pb.redirectErrorStream(true);
        
        List<GpuInfo> gpus = new ArrayList<>();
        try{
                Process process = pb.start();
                try(BufferedReader br = new BufferedReader(new InputStreamReader(process.getInputStream(),StandardCharsets.UTF_8))){
                        String line;
                        while((line = br.readLine())!=null){
                                String[] parts = line.split(",\\s*");
                                if(parts.length<7){
                                        continue;
                                }
                                int index = Integer.parseInt(parts[0].trim());
                                String uuid = parts[1].trim();
                                String name = parts[2].trim();
                                long totalVramMb = parseSafeLong(parts[3]);
                                long freeVramMb = parseSafeLong(parts[4]);
                                long usedVramMb = parseSafeLong(parts[5]);
                                int utilPct = parseSafeInt(parts[6]);

                                boolean idle = freeVramMb >= MIN_IDLE_VRAM_MB && utilPct <= MAX_IDLE_UTIL_PCT;
                                GpuInfo gpuInfo = new GpuInfo(
                                                index,
                                                uuid,
                                                name,
                                                totalVramMb,
                                                freeVramMb,
                                                usedVramMb,
                                                utilPct,
                                                idle
                                );
                                gpus.add(gpuInfo);
                        }
                }
                
                if(!process.waitFor(5, TimeUnit.SECONDS)){
                        process.destroyForcibly();
                        return List.of();
                }
                int exitValue = process.exitValue();
                if(exitValue!=0){
                        return List.of();
                }
        }
        catch(Exception e){
                System.out.println("Error while executing nvidia-smi: " + e.getMessage());
                return List.of();
        }
        return gpus;
    }

    private boolean hasNvidiaDockerRuntime(){
        return true;
    }

    private Long parseSafeLong(String raw){
        try{
            return Long.parseLong(raw.trim());
        }catch(NumberFormatException e){
            return 0L;
        }
    }

    private Integer parseSafeInt(String raw){
        try{
                return Integer.parseInt(raw.trim());
        }
        catch(NumberFormatException e){
            return 0;
        }
    }
}