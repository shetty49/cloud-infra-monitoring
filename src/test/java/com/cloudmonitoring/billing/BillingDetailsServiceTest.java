package com.cloudmonitoring.billing;

import com.cloudmonitoring.account.AwsAccountRoleService;
import com.cloudmonitoring.account.CloudAccount;
import com.cloudmonitoring.account.CloudAccountService;
import com.cloudmonitoring.account.CloudProvider;
import com.cloudmonitoring.organization.Organization;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Collections;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.costexplorer.CostExplorerClient;
import software.amazon.awssdk.services.costexplorer.model.GetCostAndUsageRequest;
import software.amazon.awssdk.services.costexplorer.model.GetCostAndUsageResponse;
import software.amazon.awssdk.services.costexplorer.model.Group;
import software.amazon.awssdk.services.costexplorer.model.MetricValue;
import software.amazon.awssdk.services.costexplorer.model.ResultByTime;
import software.amazon.awssdk.services.freetier.FreeTierClient;
import software.amazon.awssdk.services.freetier.model.FreeTierUsage;
import software.amazon.awssdk.services.freetier.model.FreeTierException;
import software.amazon.awssdk.services.freetier.model.GetFreeTierUsageRequest;
import software.amazon.awssdk.services.freetier.model.GetFreeTierUsageResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class BillingDetailsServiceTest {

    private CloudAccount account;
    private CloudAccountService accountService;
    private AwsAccountRoleService roleService;
    private BillingDetailsService service;

    @BeforeEach
    public void setUp() {
        account = new CloudAccount(new Organization("Engineering"), CloudProvider.AWS,
                "123456789012", "Production", null);
        accountService = mock(CloudAccountService.class);
        roleService = mock(AwsAccountRoleService.class);
        when(accountService.findById(account.getId())).thenReturn(account);
        service = new BillingDetailsService(accountService, roleService);
    }

    @Test
    public void aggregatesAllCostPagesAndCachesTheResult() {
        AwsAccountRoleService.CostExplorerSession session =
                mock(AwsAccountRoleService.CostExplorerSession.class);
        CostExplorerClient client = mock(CostExplorerClient.class);
        when(roleService.openCostExplorerSession(account)).thenReturn(session);
        when(session.getClient()).thenReturn(client);

        GetCostAndUsageResponse firstPage = GetCostAndUsageResponse.builder()
                .resultsByTime(ResultByTime.builder()
                        .estimated(true)
                        .groups(group("Amazon EC2", "USE1-BoxUsage:t3.micro", "0.10"))
                        .build())
                .nextPageToken("next-page")
                .build();
        GetCostAndUsageResponse secondPage = GetCostAndUsageResponse.builder()
                .resultsByTime(ResultByTime.builder()
                        .estimated(false)
                        .groups(group("Amazon EC2", "USE1-BoxUsage:t3.micro", "0.30"),
                                group("Amazon S3", "USE1-Requests-Tier1", "-0.02"))
                        .build())
                .build();
        when(client.getCostAndUsage(any(GetCostAndUsageRequest.class)))
                .thenReturn(firstPage, secondPage);

        LocalDate end = LocalDate.now(ZoneOffset.UTC).minusDays(1);
        LocalDate start = end.minusDays(1);
        BillingDetailsService.CostBreakdownResponse response =
                service.costBreakdown(account.getId(), start, end, false);

        assertEquals(new BigDecimal("0.38"), response.getTotalCost());
        assertEquals(2, response.getItems().size());
        assertEquals(new BigDecimal("0.40"), response.getItems().get(0).getAmount());
        assertEquals("CHARGE", response.getItems().get(0).getChargeStatus());
        assertEquals("CREDIT_OR_ADJUSTMENT", response.getItems().get(1).getChargeStatus());
        assertTrue(response.isEstimated());

        BillingDetailsService.CostBreakdownResponse cached =
                service.costBreakdown(account.getId(), start, end, false);
        assertTrue(cached.isCached());
        verify(client, times(2)).getCostAndUsage(any(GetCostAndUsageRequest.class));

        ArgumentCaptor<GetCostAndUsageRequest> captor =
                ArgumentCaptor.forClass(GetCostAndUsageRequest.class);
        verify(client, times(2)).getCostAndUsage(captor.capture());
        assertEquals(end.plusDays(1).toString(), captor.getAllValues().get(0).timePeriod().end());
        assertEquals("SERVICE", captor.getAllValues().get(0).groupBy().get(0).key());
        assertEquals("USAGE_TYPE", captor.getAllValues().get(0).groupBy().get(1).key());
    }

    @Test
    public void mapsFreeTierOfferUsageSeparatelyFromCosts() {
        AwsAccountRoleService.FreeTierSession session =
                mock(AwsAccountRoleService.FreeTierSession.class);
        FreeTierClient client = mock(FreeTierClient.class);
        when(roleService.openFreeTierSession(account)).thenReturn(session);
        when(session.getClient()).thenReturn(client);
        when(client.getFreeTierUsage(any(GetFreeTierUsageRequest.class)))
                .thenReturn(GetFreeTierUsageResponse.builder()
                .freeTierUsages(FreeTierUsage.builder()
                        .service("Amazon S3")
                        .operation("PutObject")
                        .usageType("Requests-Tier1")
                        .region("us-east-1")
                        .actualUsageAmount(12.0)
                        .forecastedUsageAmount(20.0)
                        .limit(1000.0)
                        .unit("Requests")
                        .description("S3 requests")
                        .freeTierType("ALWAYS_FREE")
                        .build())
                .nextToken("next-page")
                .build(),
                GetFreeTierUsageResponse.builder()
                        .freeTierUsages(FreeTierUsage.builder()
                                .service("Amazon EC2")
                                .usageType("BoxUsage")
                                .actualUsageAmount(1.0)
                                .forecastedUsageAmount(1.0)
                                .limit(750.0)
                                .unit("Hours")
                                .description("EC2 hours")
                                .freeTierType("12_MONTHS")
                                .build())
                        .build());

        BillingDetailsService.FreeTierUsageResponse response =
                service.freeTierUsage(account.getId(), false);

        assertEquals(2, response.getUsages().size());
        BillingDetailsService.FreeTierOfferUsage s3Usage = response.getUsages().stream()
                .filter(usage -> "Amazon S3".equals(usage.getService()))
                .findFirst().orElseThrow(AssertionError::new);
        assertEquals(new BigDecimal("12.0"), s3Usage.getActualUsageAmount());
        assertEquals(new BigDecimal("20.0"), s3Usage.getForecastedUsageAmount());
        assertEquals("ALWAYS_FREE", s3Usage.getFreeTierType());
        verify(client, times(2)).getFreeTierUsage(any(GetFreeTierUsageRequest.class));
    }

    @Test
    public void rejectsFutureCostEndDateBeforeCallingAws() {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);

        assertThrows(InvalidCostDateRangeException.class,
                () -> service.costBreakdown(account.getId(), today, today.plusDays(1), false));
    }

    @Test
    public void doesNotHideFreeTierPermissionFailuresAsEmptyUsage() {
        AwsAccountRoleService.FreeTierSession session =
                mock(AwsAccountRoleService.FreeTierSession.class);
        FreeTierClient client = mock(FreeTierClient.class);
        when(roleService.openFreeTierSession(account)).thenReturn(session);
        when(session.getClient()).thenReturn(client);
        when(client.getFreeTierUsage(any(GetFreeTierUsageRequest.class)))
                .thenThrow(FreeTierException.builder().message("Access denied").build());

        AwsFreeTierQueryException exception = assertThrows(AwsFreeTierQueryException.class,
                () -> service.freeTierUsage(account.getId(), false));

        assertTrue(exception.getMessage().contains("freetier:GetFreeTierUsage"));
    }

    private Group group(String service, String usageType, String amount) {
        return Group.builder()
                .keys(Arrays.asList(service, usageType))
                .metrics(Collections.singletonMap("UnblendedCost", MetricValue.builder()
                        .amount(amount)
                        .unit("USD")
                        .build()))
                .build();
    }
}
