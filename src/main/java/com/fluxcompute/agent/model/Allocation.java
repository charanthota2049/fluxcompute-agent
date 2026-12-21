package com.fluxcompute.agent.model;

public record Allocation(double cpuPercentage, double gpuPercentage, long cpuNanos,
                         long refreshedAtNanos, long restrictionVersion) {
    public static long cpuBudget(int logicalCores, double percentage) {
        validatePercentage(percentage);
        if (logicalCores <= 0) throw new IllegalArgumentException("CPU core count must be positive");
        long nanos = (long) Math.floor(logicalCores * (percentage / 100.0) * 1_000_000_000L);
        // Docker requires at least 0.01 CPU. Never round a provider's limit up.
        if (nanos > 0 && nanos < 10_000_000L) {
            throw new IllegalArgumentException("CPU allocation is below Docker's 0.01 CPU minimum");
        }
        return nanos;
    }

    public static void validatePercentage(double value) {
        if (!Double.isFinite(value) || value < 0 || value > 100) {
            throw new IllegalArgumentException("Allocation must be a finite percentage between 0 and 100");
        }
    }
}
