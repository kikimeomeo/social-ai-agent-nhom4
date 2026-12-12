package com.tuankiet.myapplication.util;

import com.tuankiet.myapplication.model.AnalyticsData;
import org.junit.Test;
import static org.junit.Assert.*;

public class WeeklyInsightsGeneratorTest {
    @Test public void missingComparisonIsExplicitAndHasThreeActions() {
        AnalyticsData data = new AnalyticsData();
        data.setWeeklyEngagement(-1);
        String report = WeeklyInsightsGenerator.localReport(data, true);
        assertTrue(report.contains("Not enough measurements"));
        assertTrue(report.contains("Local report"));
        assertTrue(report.contains("\n1."));
        assertTrue(report.contains("\n2."));
        assertTrue(report.contains("\n3."));
        assertFalse(report.contains("%"));
    }
    @Test public void zeroIsAMeasurementAndVietnameseIsSupported() {
        AnalyticsData data = new AnalyticsData();
        data.setWeeklyEngagement(0);
        assertTrue(WeeklyInsightsGenerator.localReport(data, false).contains("7 ngày: 0"));
    }
}
