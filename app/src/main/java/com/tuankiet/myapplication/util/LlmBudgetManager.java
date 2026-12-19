package com.tuankiet.myapplication.util;

import java.math.BigDecimal;

/** Budget comparisons use ledger totals and exact decimal arithmetic. */
public final class LlmBudgetManager {
    public enum Level { ALLOWED, WARNING, BLOCKED }

    public static final class Status {
        public final Level level;
        public final boolean tokensBlocked;
        public final boolean costBlocked;
        public Status(Level level, boolean tokensBlocked, boolean costBlocked) {
            this.level = level;
            this.tokensBlocked = tokensBlocked;
            this.costBlocked = costBlocked;
        }
    }

    private LlmBudgetManager() {}

    public static final class ExceededException extends java.io.IOException {
        public ExceededException() { super("LLM budget limit reached"); }
    }

    public static void requireAvailable(android.content.Context context) throws ExceededException {
        if (current(context).level == Level.BLOCKED) throw new ExceededException();
    }

    public static Status evaluate(long tokensUsed, long dailyLimit, BigDecimal costUsed, BigDecimal monthlyLimit) {
        if (tokensUsed < 0 || dailyLimit < 0 || costUsed == null || monthlyLimit == null ||
                costUsed.signum() < 0 || monthlyLimit.signum() < 0) throw new IllegalArgumentException("Invalid budget totals");
        boolean tokensBlocked = dailyLimit > 0 && tokensUsed >= dailyLimit;
        boolean costBlocked = monthlyLimit.signum() > 0 && costUsed.compareTo(monthlyLimit) >= 0;
        if (tokensBlocked || costBlocked) return new Status(Level.BLOCKED, tokensBlocked, costBlocked);
        boolean tokenWarning = dailyLimit > 0 && BigDecimal.valueOf(tokensUsed).compareTo(
                BigDecimal.valueOf(dailyLimit).multiply(new BigDecimal("0.8"))) >= 0;
        boolean costWarning = monthlyLimit.signum() > 0 && costUsed.compareTo(monthlyLimit.multiply(new BigDecimal("0.8"))) >= 0;
        return new Status(tokenWarning || costWarning ? Level.WARNING : Level.ALLOWED, false, false);
    }

    public static Status current(android.content.Context context) {
        com.tuankiet.myapplication.data.SecurePreferenceManager prefs =
                com.tuankiet.myapplication.data.SecurePreferenceManager.getInstance(context);
        com.tuankiet.myapplication.data.DatabaseHelper db = com.tuankiet.myapplication.data.DatabaseHelper.getInstance(context);
        java.util.Calendar day = java.util.Calendar.getInstance();
        day.set(java.util.Calendar.HOUR_OF_DAY, 0);
        day.set(java.util.Calendar.MINUTE, 0);
        day.set(java.util.Calendar.SECOND, 0);
        day.set(java.util.Calendar.MILLISECOND, 0);
        java.util.Calendar month = (java.util.Calendar) day.clone();
        month.set(java.util.Calendar.DAY_OF_MONTH, 1);
        long until = System.currentTimeMillis() + 1;
        com.tuankiet.myapplication.data.DatabaseHelper.UsageSummary daily = db.getUsageSummary(day.getTimeInMillis(), until);
        com.tuankiet.myapplication.data.DatabaseHelper.UsageSummary monthly = db.getUsageSummary(month.getTimeInMillis(), until);
        return evaluate(daily.tokens, prefs.getDailyTokenLimit(), monthly.reportedCost.add(monthly.estimatedCost), prefs.getMonthlyCostLimit());
    }
}
