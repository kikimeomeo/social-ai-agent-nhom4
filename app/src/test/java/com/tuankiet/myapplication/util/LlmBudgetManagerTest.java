package com.tuankiet.myapplication.util;

import org.junit.Test;
import java.math.BigDecimal;
import static org.junit.Assert.*;

public class LlmBudgetManagerTest {
    @Test public void dailyThresholdsIncludeExactBoundaries() {
        assertEquals(LlmBudgetManager.Level.ALLOWED, level(79, 100, "0", "0"));
        assertEquals(LlmBudgetManager.Level.WARNING, level(80, 100, "0", "0"));
        assertEquals(LlmBudgetManager.Level.WARNING, level(99, 100, "0", "0"));
        assertEquals(LlmBudgetManager.Level.BLOCKED, level(100, 100, "0", "0"));
        assertEquals(LlmBudgetManager.Level.BLOCKED, level(101, 100, "0", "0"));
    }
    @Test public void monthlyThresholdsUseExactDecimals() {
        assertEquals(LlmBudgetManager.Level.ALLOWED, level(0, 0, "0.799999", "1"));
        assertEquals(LlmBudgetManager.Level.WARNING, level(0, 0, "0.8", "1"));
        assertEquals(LlmBudgetManager.Level.WARNING, level(0, 0, "0.999999", "1"));
        assertEquals(LlmBudgetManager.Level.BLOCKED, level(0, 0, "1", "1"));
        assertEquals(LlmBudgetManager.Level.BLOCKED, level(0, 0, "1.01", "1"));
    }
    @Test public void zeroLimitsAreUnlimited() {
        assertEquals(LlmBudgetManager.Level.ALLOWED, level(Long.MAX_VALUE, 0, "999999", "0"));
    }
    @Test public void eitherLimitCanBlockWithoutOverflow() {
        assertEquals(LlmBudgetManager.Level.WARNING, level(Long.MAX_VALUE - 1, Long.MAX_VALUE, "0", "0"));
        LlmBudgetManager.Status status = LlmBudgetManager.evaluate(0, 100, new BigDecimal("2"), BigDecimal.ONE);
        assertFalse(status.tokensBlocked);
        assertTrue(status.costBlocked);
    }
    @Test(expected = IllegalArgumentException.class) public void negativeLimitsAreRejected() {
        level(0, -1, "0", "0");
    }
    private LlmBudgetManager.Level level(long used, long limit, String cost, String costLimit) {
        return LlmBudgetManager.evaluate(used, limit, new BigDecimal(cost), new BigDecimal(costLimit)).level;
    }
}
