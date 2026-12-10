package com.cloudmonitoring.alerts;

import com.cloudmonitoring.account.AwsAccountRoleService;
import com.cloudmonitoring.account.CloudAccountService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

public class Ec2CpuAlertPollerTest {

    @Test
    public void cpuAlertRequiresTwoConsecutiveFiveMinuteAveragesAtThreshold() {
        Ec2CpuAlertPoller poller = createPoller();
        Instant now = Instant.now();

        Ec2CpuAlertPoller.CpuEvaluation high = poller.evaluate(points(now, 95.0), now, 90.0);
        assertEquals(95.0, high.getAverage());
        assertTrue(high.isThresholdExceeded());

        List<Ec2CpuAlertPoller.MetricPoint> belowThreshold = points(now, 95.0);
        belowThreshold.set(1, new Ec2CpuAlertPoller.MetricPoint(
                belowThreshold.get(1).getTimestamp(), 80.0));
        Ec2CpuAlertPoller.CpuEvaluation mixed = poller.evaluate(belowThreshold, now, 90.0);
        assertFalse(mixed.isThresholdExceeded());
    }

    @Test
    public void cpuAlertRequiresACompleteRecentWindow() {
        Ec2CpuAlertPoller poller = createPoller();
        Instant now = Instant.now();
        List<Ec2CpuAlertPoller.MetricPoint> missingReading = points(now, 95.0);
        missingReading.remove(1);
        assertNull(poller.evaluate(missingReading, now, 90.0));

        List<Ec2CpuAlertPoller.MetricPoint> staleWindow = points(now.minusSeconds(600), 95.0);
        assertNull(poller.evaluate(staleWindow, now, 90.0));
    }

    private Ec2CpuAlertPoller createPoller() {
        return new Ec2CpuAlertPoller(mock(CloudAccountService.class),
                mock(AwsAccountRoleService.class), new AlertService(), "us-east-1");
    }

    private List<Ec2CpuAlertPoller.MetricPoint> points(Instant now, double value) {
        List<Ec2CpuAlertPoller.MetricPoint> points = new ArrayList<>();
        for (int index = 0; index < 2; index++) {
            points.add(new Ec2CpuAlertPoller.MetricPoint(
                    now.minusSeconds((2 - index) * 300L), value));
        }
        return points;
    }
}
