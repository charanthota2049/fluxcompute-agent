package com.fluxcompute.agent.service;

import com.fluxcompute.agent.model.Allocation;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AllocationTests {
    @Test void scalesBudgetAcrossLogicalCoresAndDisablesAtZero() {
        assertEquals(4_000_000_000L, Allocation.cpuBudget(8, 50));
        assertEquals(500_000_000L, Allocation.cpuBudget(2, 25));
        assertEquals(0, Allocation.cpuBudget(8, 0));
    }
    @Test void rejectsInvalidAndUnenforceableBudgets() {
        for (double value : new double[]{-1, 101, Double.NaN, Double.POSITIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class, () -> Allocation.cpuBudget(8, value));
        }
        assertThrows(IllegalArgumentException.class, () -> Allocation.cpuBudget(0, 50));
        assertThrows(IllegalArgumentException.class, () -> Allocation.cpuBudget(1, 0.1));
    }
}
