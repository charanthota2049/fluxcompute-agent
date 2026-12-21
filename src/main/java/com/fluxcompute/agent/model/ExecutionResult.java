package com.fluxcompute.agent.model;

public record ExecutionResult(String status, long exitCode, String logs) {
    public static ExecutionResult failed(String reason) {
        return new ExecutionResult("FAILED", -1, reason);
    }
}
