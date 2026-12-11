package com.cloudmonitoring;

import com.cloudmonitoring.alerts.AlertService;
import com.cloudmonitoring.architecture.AwsNetworkFlowRecorder;
import com.cloudmonitoring.billing.BillingReportStorageService;
import com.cloudmonitoring.billing.DailyCostStorageService;
import com.cloudmonitoring.billing.ForecastStatus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;
import software.amazon.awssdk.services.costexplorer.CostExplorerClient;
import software.amazon.awssdk.services.costexplorer.model.DateInterval;
import software.amazon.awssdk.services.costexplorer.model.GetCostAndUsageRequest;
import software.amazon.awssdk.services.costexplorer.model.GetCostAndUsageResponse;
import software.amazon.awssdk.services.costexplorer.model.GetCostForecastRequest;
import software.amazon.awssdk.services.costexplorer.model.GetCostForecastResponse;
import software.amazon.awssdk.services.costexplorer.model.Granularity;
import software.amazon.awssdk.services.costexplorer.model.MetricValue;
import software.amazon.awssdk.services.costexplorer.model.ResultByTime;
import software.amazon.awssdk.services.freetier.FreeTierClient;
import software.amazon.awssdk.services.freetier.model.FreeTierException;
import software.amazon.awssdk.services.freetier.model.GetFreeTierUsageRequest;
import software.amazon.awssdk.services.freetier.model.GetFreeTierUsageResponse;
import software.amazon.awssdk.services.resourceexplorer2.ResourceExplorer2Client;
import software.amazon.awssdk.services.resourceexplorer2.model.ResourceCount;
import software.amazon.awssdk.services.resourceexplorer2.model.SearchRequest;
import software.amazon.awssdk.services.resourceexplorer2.model.SearchResponse;
import software.amazon.awssdk.services.sts.StsClient;
import software.amazon.awssdk.services.sts.model.AssumeRoleRequest;
import software.amazon.awssdk.services.sts.model.AssumeRoleResponse;
import software.amazon.awssdk.services.sts.model.AssumedRoleUser;
import software.amazon.awssdk.services.sts.model.GetCallerIdentityResponse;

import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = {
        "cloud-monitoring.login-activity.polling-enabled=false"
})
@AutoConfigureMockMvc
public class CloudMonitoringApplicationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private DailyCostStorageService dailyCostStorage;

    @Autowired
    private BillingReportStorageService billingReportStorage;

    @Autowired
    private AlertService alertService;

    @Autowired
    private AwsNetworkFlowRecorder networkRecorder;

    @MockBean
    private StsClient stsClient;

    @MockBean
    private CostExplorerClient costExplorerClient;

    @MockBean
    private FreeTierClient freeTierClient;

    @MockBean
    private ResourceExplorer2Client resourceExplorer2Client;

    @Test
    public void healthEndpointReportsServiceAsUp() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"status\":\"UP\"}"));
    }

    @Test
    public void staticPagesDoNotReuseOldJarTimestamps() throws Exception {
        mockMvc.perform(get("/accounts.html").header("If-Modified-Since", "Fri, 01 Feb 1980 00:00:00 GMT"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"));
        mockMvc.perform(get("/api/v1/activity/events").param("view", "invalid"))
                .andExpect(status().isBadRequest());
    }

    @Test
    public void architectureNavigationIsAvailableOnAllPages() throws Exception {
        for (String page : new String[]{"/index.html", "/accounts.html", "/resources.html",
                "/architecture.html", "/activity.html", "/alerts.html"}) {
            mockMvc.perform(get(page))
                    .andExpect(status().isOk())
                    .andExpect(content().string(containsString("href=\"/architecture.html?v=topology-3\"")));
        }
        mockMvc.perform(get("/api/v1/architecture/topology").param("accountId", "missing"))
                .andExpect(status().isNotFound());
    }

    @Test
    public void removingAccountClearsItsDataButPreservesOtherAccounts() throws Exception {
        String first = createCloudAccount("111111111111", "Remove test first");
        String second = createCloudAccount("222222222222", "Remove test second");
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        for (String id : new String[]{first, second}) {
            dailyCostStorage.save(id, today, today,
                    Collections.singletonMap(today,
                            new DailyCostStorageService.CostValue(BigDecimal.ONE, "USD")), Instant.now());
            billingReportStorage.saveFirstForDate(id, today, BigDecimal.ONE, BigDecimal.ONE,
                    ForecastStatus.AVAILABLE, null, BigDecimal.ONE, BigDecimal.ONE,
                    "USD", "UnblendedCost", Instant.now());
            alertService.evaluateCpuCondition(id, "Test", "us-east-1", "i-test", "Test",
                    80, 90.0, true);
            try (AwsNetworkFlowRecorder.AccountScope ignored = networkRecorder.forAccount(id)) {
                networkRecorder.recordAttempt("sts", "GetCallerIdentity", URI.create("https://localhost/"));
            }
        }

        mockMvc.perform(delete("/api/v1/accounts/" + first)).andExpect(status().isNoContent());
        mockMvc.perform(delete("/api/v1/accounts/" + first)).andExpect(status().isNotFound());
        assertTrue(dailyCostStorage.find(first, today, today).isEmpty());
        assertFalse(dailyCostStorage.find(second, today, today).isEmpty());
        assertFalse(billingReportStorage.findForDate(first, today).isPresent());
        assertTrue(billingReportStorage.findForDate(second, today).isPresent());
        assertFalse(alertService.latest(true).getAlerts().stream()
                .anyMatch(alert -> first.equals(alert.getAccountId())));
        assertTrue(alertService.latest(true).getAlerts().stream()
                .anyMatch(alert -> second.equals(alert.getAccountId())));
        assertTrue(networkRecorder.snapshot(first, "", "AWS", "localhost", 8080, false)
                .getEndpoints().isEmpty());
        try (AwsNetworkFlowRecorder.AccountScope ignored = networkRecorder.forAccount(first)) {
            assertEquals(null, networkRecorder.recordAttempt(
                    "sts", "GetCallerIdentity", URI.create("https://localhost/")));
        }
        assertEquals(1, networkRecorder.snapshot(second, "", "AWS", "localhost", 8080, false)
                .getEndpoints().size());
        mockMvc.perform(get("/api/v1/architecture/network").param("accountId", first))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/architecture/network").param("accountId", second))
                .andExpect(status().isOk());
        mockMvc.perform(delete("/api/v1/accounts/" + second)).andExpect(status().isNoContent());
        String registeredAgain = createCloudAccount("111111111111", "Registered again");
        mockMvc.perform(delete("/api/v1/accounts/" + registeredAgain)).andExpect(status().isNoContent());
    }

    @Test
    public void architecturePageAndNetworkSnapshotAreAvailable() throws Exception {
        mockMvc.perform(get("/architecture.html"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString(
                        "Observed protocol and port matrix")));

        mockMvc.perform(get("/api/v1/architecture/network"))
                .andExpect(status().isBadRequest());

        String productionAccountId = createCloudAccount(
                Long.toString(100000000000L + Math.abs(UUID.randomUUID().getLeastSignificantBits() % 899999999999L)),
                "Architecture production");
        mockMvc.perform(get("/api/v1/architecture/network")
                        .param("accountId", productionAccountId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountId", is(productionAccountId)))
                .andExpect(jsonPath("$.accountName", is("Architecture production")))
                .andExpect(jsonPath("$.listenerScope", is("LOOPBACK_ONLY")))
                .andExpect(jsonPath("$.allowRulesAvailable", is(false)))
                .andExpect(jsonPath("$.vpcRouteTablesAvailable", is(false)))
                .andExpect(jsonPath("$.endpoints.length()", is(0)));

        String sandboxAccountId = createCloudAccount(
                Long.toString(100000000000L + Math.abs(UUID.randomUUID().getLeastSignificantBits() % 899999999999L)),
                "Architecture sandbox");
        mockMvc.perform(get("/api/v1/architecture/network")
                        .param("accountId", sandboxAccountId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountId", is(sandboxAccountId)))
                .andExpect(jsonPath("$.accountName", is("Architecture sandbox")))
                .andExpect(jsonPath("$.endpoints.length()", is(0)));
    }

    @Test
    public void loginActivityEndpointReturnsRecentActivitySnapshot() throws Exception {
        mockMvc.perform(get("/api/v1/activity/logins"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.events.length()", is(0)))
                .andExpect(jsonPath("$.warnings.length()", is(0)))
                .andExpect(jsonPath("$.refreshing", is(false)));

        mockMvc.perform(get("/api/v1/activity/events"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.events.length()", is(0)))
                .andExpect(jsonPath("$.refreshing", is(false)));
    }

    @Test
    public void detailedBillingEndpointsReturnGroupedCostAndFreeTierShapes() throws Exception {
        mockMvc.perform(get("/index.html"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString(
                        "Service costs and Free Tier usage")));

        String organizationId = createOrganization("Detailed billing " + UUID.randomUUID());
        String providerAccountId = Long.toString(
                100000000000L + Math.abs(UUID.randomUUID().getLeastSignificantBits() % 899999999999L));
        when(stsClient.getCallerIdentity())
                .thenReturn(GetCallerIdentityResponse.builder().account(providerAccountId).build());
        String accountResponse = mockMvc.perform(post("/api/v1/organizations/" + organizationId + "/accounts")
                        .contentType(APPLICATION_JSON)
                        .content("{\"provider\":\"AWS\",\"providerAccountId\":\""
                                + providerAccountId + "\",\"name\":\"Detailed billing test\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String accountId = objectMapper.readTree(accountResponse).get("id").asText();
        when(costExplorerClient.getCostAndUsage(any(GetCostAndUsageRequest.class)))
                .thenReturn(GetCostAndUsageResponse.builder()
                        .resultsByTime(Collections.emptyList())
                        .build());
        when(freeTierClient.getFreeTierUsage(any(GetFreeTierUsageRequest.class)))
                .thenReturn(GetFreeTierUsageResponse.builder()
                        .freeTierUsages(Collections.emptyList())
                        .build());

        LocalDate end = LocalDate.now(ZoneOffset.UTC);
        LocalDate start = end.minusDays(1);
        mockMvc.perform(get("/api/v1/accounts/" + accountId + "/billing/cost-breakdown")
                        .param("start", start.toString())
                        .param("end", end.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metric", is("UnblendedCost")))
                .andExpect(jsonPath("$.totalCost", is(0)))
                .andExpect(jsonPath("$.items.length()", is(0)));

        mockMvc.perform(get("/api/v1/accounts/" + accountId + "/billing/free-tier-usage"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.usages.length()", is(0)));

        when(freeTierClient.getFreeTierUsage(any(GetFreeTierUsageRequest.class)))
                .thenThrow(FreeTierException.builder().message("Access denied").build());
        mockMvc.perform(get("/api/v1/accounts/" + accountId + "/billing/free-tier-usage")
                        .param("refresh", "true"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.message", org.hamcrest.Matchers.containsString(
                        "freetier:GetFreeTierUsage")));
    }

    @Test
    public void resourceInventoryPageAndEndpointAreAvailable() throws Exception {
        mockMvc.perform(get("/resources.html"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString(
                        "Search indexed resources")));

        String organizationId = createOrganization("Resource inventory " + UUID.randomUUID());
        String providerAccountId = "123456789011";
        when(stsClient.getCallerIdentity())
                .thenReturn(GetCallerIdentityResponse.builder().account(providerAccountId).build());
        String accountResponse = mockMvc.perform(post("/api/v1/organizations/" + organizationId + "/accounts")
                        .contentType(APPLICATION_JSON)
                        .content("{\"provider\":\"AWS\",\"providerAccountId\":\""
                                + providerAccountId + "\",\"name\":\"Inventory test\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String accountId = objectMapper.readTree(accountResponse).get("id").asText();
        when(resourceExplorer2Client.search(any(SearchRequest.class)))
                .thenReturn(SearchResponse.builder()
                        .resources(software.amazon.awssdk.services.resourceexplorer2.model.Resource.builder()
                                .arn("arn:aws:ec2:us-east-1:123456789011:instance/i-example")
                                .owningAccountId(providerAccountId)
                                .service("ec2")
                                .resourceType("ec2:instance")
                                .region("us-east-1")
                                .build())
                        .count(ResourceCount.builder().totalResources(1L).complete(true).build())
                        .viewArn("arn:aws:resource-explorer-2:us-east-1:123456789011:view/default/1")
                        .build());

        mockMvc.perform(get("/api/v1/accounts/" + accountId + "/resources").param("query", "*"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resources.length()", is(1)))
                .andExpect(jsonPath("$.resources[0].service", is("ec2")))
                .andExpect(jsonPath("$.resources[0].resourceType", is("ec2:instance")))
                .andExpect(jsonPath("$.searchRegion", is("us-east-1")));
    }

    @Test
    public void alertEndpointsExposeRulesAndAllowPerAccountConfiguration() throws Exception {
        mockMvc.perform(get("/alerts.html"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("IMPORTANT CHANGES ONLY")));

        String organizationId = createOrganization("Alerts " + UUID.randomUUID());
        String providerAccountId = Long.toString(
                100000000000L + Math.abs(UUID.randomUUID().getLeastSignificantBits() % 899999999999L));
        when(stsClient.getCallerIdentity())
                .thenReturn(GetCallerIdentityResponse.builder().account(providerAccountId).build());
        String response = mockMvc.perform(post("/api/v1/organizations/" + organizationId + "/accounts")
                        .contentType(APPLICATION_JSON)
                        .content("{\"provider\":\"AWS\",\"providerAccountId\":\""
                                + providerAccountId + "\",\"name\":\"Alerts test\"}"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String cloudAccountId = objectMapper.readTree(response).get("id").asText();

        mockMvc.perform(get("/api/v1/alerts/rules"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].networkChangesEnabled", is(true)))
                .andExpect(jsonPath("$[0].cpuThresholdPercent", is(90.0)));

        mockMvc.perform(put("/api/v1/alerts/rules/" + cloudAccountId)
                        .contentType(APPLICATION_JSON)
                        .content("{\"networkChangesEnabled\":false,"
                                + "\"resourceDeletionsEnabled\":true,"
                                + "\"identityChangesEnabled\":true,"
                                + "\"cpuEnabled\":false,"
                                + "\"cpuThresholdPercent\":85,"
                                + "\"monthlyBudgetAmount\":250.00}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.networkChangesEnabled", is(false)))
                .andExpect(jsonPath("$.monthlyBudgetAmount", is(250.0)));

        mockMvc.perform(get("/api/v1/alerts"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.alerts.length()", is(0)))
                .andExpect(jsonPath("$.openCount", is(0)));
    }

    @Test
    public void rejectsInvalidLoginActivityLimit() throws Exception {
        mockMvc.perform(get("/api/v1/activity/logins").param("limit", "501"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", is("Login activity limit must be between 1 and 500")));
    }

    @Test
    public void registersAndListsOrganizationCloudAccounts() throws Exception {
        String organizationId = createOrganization("Engineering " + UUID.randomUUID());
        String providerAccountId = "123456789012";
        String accountRequest = "{\"provider\":\"AWS\",\"providerAccountId\":\""
                + providerAccountId + "\",\"name\":\"Production\"}";
        org.mockito.Mockito.when(stsClient.getCallerIdentity())
                .thenReturn(GetCallerIdentityResponse.builder().account(providerAccountId).build());

        String createResponse = mockMvc.perform(post("/api/v1/organizations/" + organizationId + "/accounts")
                        .contentType(APPLICATION_JSON).content(accountRequest))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.provider", is("AWS")))
                .andExpect(jsonPath("$.organizationId", is(organizationId)))
                .andReturn().getResponse().getContentAsString();
        String cloudAccountId = objectMapper.readTree(createResponse).get("id").asText();

        mockMvc.perform(get("/api/v1/organizations/" + organizationId + "/accounts"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].providerAccountId", is(providerAccountId)))
                .andExpect(jsonPath("$[0].name", is("Production")));

        mockMvc.perform(post("/api/v1/accounts/" + cloudAccountId + "/connection-test"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.connected", is(true)))
                .andExpect(jsonPath("$.accountId", is(providerAccountId)));

        mockMvc.perform(post("/api/v1/organizations/" + organizationId + "/accounts")
                        .contentType(APPLICATION_JSON).content(accountRequest))
                .andExpect(status().isConflict());
    }

    @Test
    public void rejectsConnectionWhenTargetRoleCannotBeAssumed() throws Exception {
        String organizationId = createOrganization("Finance " + UUID.randomUUID());
        String accountRequest = "{\"provider\":\"AWS\",\"providerAccountId\":\"210987654321\","
                + "\"name\":\"Finance\"}";
        org.mockito.Mockito.when(stsClient.getCallerIdentity())
                .thenReturn(GetCallerIdentityResponse.builder().account("210987654321").build());
        String createResponse = mockMvc.perform(post("/api/v1/organizations/" + organizationId + "/accounts")
                        .contentType(APPLICATION_JSON).content(accountRequest))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String cloudAccountId = objectMapper.readTree(createResponse).get("id").asText();

        org.mockito.Mockito.when(stsClient.getCallerIdentity())
                .thenReturn(GetCallerIdentityResponse.builder().account("999999999999").build());
        when(stsClient.assumeRole(any(AssumeRoleRequest.class)))
                .thenThrow(software.amazon.awssdk.services.sts.model.StsException.builder()
                        .message("Access denied").build());

        mockMvc.perform(post("/api/v1/accounts/" + cloudAccountId + "/connection-test"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.message").value(
                        org.hamcrest.Matchers.containsString("Could not assume the target AWS role")));
    }

    @Test
    public void verifiesAwsAccountBeforeRegistrationAndDoesNotSaveMismatches() throws Exception {
        String organizationId = createOrganization("Verified account " + UUID.randomUUID());
        String expectedAccountId = "123456789098";
        String request = "{\"provider\":\"AWS\",\"providerAccountId\":\""
                + expectedAccountId + "\",\"name\":\"Verified\"}";

        when(stsClient.getCallerIdentity())
                .thenReturn(GetCallerIdentityResponse.builder().account(expectedAccountId).build());
        mockMvc.perform(post("/api/v1/aws/connection-check")
                        .contentType(APPLICATION_JSON)
                        .content("{\"providerAccountId\":\"" + expectedAccountId + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.connected", is(true)))
                .andExpect(jsonPath("$.accountId", is(expectedAccountId)));

        when(stsClient.getCallerIdentity())
                .thenReturn(GetCallerIdentityResponse.builder().account("987654321098").build());
        when(stsClient.assumeRole(any(AssumeRoleRequest.class)))
                .thenReturn(assumeRoleResponse("987654321098"));
        mockMvc.perform(post("/api/v1/organizations/" + organizationId + "/accounts")
                        .contentType(APPLICATION_JSON).content(request))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(
                        "The entered AWS account ID does not match the account for the configured AWS credentials"));

        mockMvc.perform(get("/api/v1/organizations/" + organizationId + "/accounts"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()", is(0)));
    }

    @Test
    public void verifiesAlreadyActiveTargetRoleWithoutAssumingItAgain() throws Exception {
        String accountId = "111122223333";
        String roleArn = "arn:aws:iam::" + accountId + ":role/CloudMonitoringReadOnly";
        when(stsClient.getCallerIdentity())
                .thenReturn(GetCallerIdentityResponse.builder()
                        .account(accountId)
                        .arn("arn:aws:sts::" + accountId
                                + ":assumed-role/CloudMonitoringReadOnly/current-session")
                        .build());

        mockMvc.perform(post("/api/v1/aws/connection-check")
                        .contentType(APPLICATION_JSON)
                        .content("{\"providerAccountId\":\"" + accountId
                                + "\",\"roleArn\":\"" + roleArn + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountId", is(accountId)))
                .andExpect(jsonPath("$.roleArn", is(roleArn)))
                .andExpect(jsonPath("$.message", is(
                        "Current AWS identity already matches the target role")));

        verify(stsClient, never()).assumeRole(any(AssumeRoleRequest.class));
    }

    @Test
    public void explainsHowToRecoverWhenTheConfiguredAwsSessionHasExpired() throws Exception {
        when(stsClient.getCallerIdentity()).thenThrow(new IllegalStateException(
                "Failed to refresh process-based credentials: Your AWS session has expired. "
                        + "Please reauthenticate using aws login."));

        mockMvc.perform(post("/api/v1/aws/connection-check")
                        .contentType(APPLICATION_JSON)
                        .content("{\"providerAccountId\":\"111122223333\"}"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.message").value(
                        "The AWS session for profile 'cloud-monitoring-java-login-sdk' has expired. "
                                + "Click 'Sign in to AWS and verify' to sign in again."));
    }

    @Test
    public void assumesTargetRoleWhenCurrentRoleIsDifferentInTheSameAccount() throws Exception {
        String accountId = "111122223333";
        String roleArn = "arn:aws:iam::" + accountId + ":role/CloudMonitoringReadOnly";
        when(stsClient.getCallerIdentity())
                .thenReturn(GetCallerIdentityResponse.builder()
                        .account(accountId)
                        .arn("arn:aws:sts::" + accountId
                                + ":assumed-role/AccountFullAccessRole/current-session")
                        .build());
        when(stsClient.assumeRole(any(AssumeRoleRequest.class)))
                .thenReturn(assumeRoleResponse(accountId));

        mockMvc.perform(post("/api/v1/aws/connection-check")
                        .contentType(APPLICATION_JSON)
                        .content("{\"providerAccountId\":\"" + accountId
                                + "\",\"roleArn\":\"" + roleArn + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message", is(
                        "Target AWS role assumed and identity verified")));

        verify(stsClient).assumeRole(any(AssumeRoleRequest.class));
    }

    @Test
    public void assumesDefaultOrConfiguredRoleForDifferentAwsAccounts() throws Exception {
        String organizationId = createOrganization("Cross-account " + UUID.randomUUID());
        String targetAccountId = "123456789098";
        String customRoleArn = "arn:aws:iam::" + targetAccountId + ":role/security/ReadOnly";
        when(stsClient.getCallerIdentity())
                .thenReturn(GetCallerIdentityResponse.builder().account("111122223333").build());
        when(stsClient.assumeRole(any(AssumeRoleRequest.class)))
                .thenReturn(assumeRoleResponse(targetAccountId));

        mockMvc.perform(post("/api/v1/aws/connection-check")
                        .contentType(APPLICATION_JSON)
                        .content("{\"providerAccountId\":\"" + targetAccountId + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountId", is(targetAccountId)))
                .andExpect(jsonPath("$.roleArn", is(
                        "arn:aws:iam::" + targetAccountId + ":role/CloudMonitoringReadOnly")));

        String accountRequest = "{\"provider\":\"AWS\",\"providerAccountId\":\"" + targetAccountId
                + "\",\"name\":\"Cross account\",\"roleArn\":\"" + customRoleArn + "\"}";
        mockMvc.perform(post("/api/v1/organizations/" + organizationId + "/accounts")
                        .contentType(APPLICATION_JSON).content(accountRequest))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.roleArn", is(customRoleArn)));

        org.mockito.ArgumentCaptor<AssumeRoleRequest> requestCaptor =
                org.mockito.ArgumentCaptor.forClass(AssumeRoleRequest.class);
        verify(stsClient, times(2)).assumeRole(requestCaptor.capture());
        org.junit.jupiter.api.Assertions.assertEquals(
                "arn:aws:iam::" + targetAccountId + ":role/CloudMonitoringReadOnly",
                requestCaptor.getAllValues().get(0).roleArn());
        org.junit.jupiter.api.Assertions.assertEquals(customRoleArn,
                requestCaptor.getAllValues().get(1).roleArn());
    }

    @Test
    public void rejectsRoleArnThatBelongsToAnotherAccountBeforeCallingSts() throws Exception {
        org.mockito.Mockito.clearInvocations(stsClient);
        mockMvc.perform(post("/api/v1/aws/connection-check")
                        .contentType(APPLICATION_JSON)
                        .content("{\"providerAccountId\":\"123456789012\","
                                + "\"roleArn\":\"arn:aws:iam::999999999999:role/CloudMonitoringReadOnly\"}"))
                .andExpect(status().isBadRequest());

        verify(stsClient, never()).getCallerIdentity();
        verify(stsClient, never()).assumeRole(any(AssumeRoleRequest.class));
    }

    @Test
    public void doesNotRegisterProvidersWithoutIdentityVerificationSupport() throws Exception {
        String organizationId = createOrganization("Unsupported provider " + UUID.randomUUID());
        String request = "{\"provider\":\"OCI\",\"providerAccountId\":\"unverified-oci-id\","
                + "\"name\":\"Unverified\"}";

        mockMvc.perform(post("/api/v1/organizations/" + organizationId + "/accounts")
                        .contentType(APPLICATION_JSON).content(request))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(
                        "Account verification is not implemented for provider: OCI"));

        verify(stsClient, never()).getCallerIdentity();
        mockMvc.perform(get("/api/v1/organizations/" + organizationId + "/accounts"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()", is(0)));
    }

    @Test
    public void rejectsInvalidAccountAndUnknownOrganization() throws Exception {
        String organizationId = createOrganization("Operations " + UUID.randomUUID());
        String invalidRequest = "{\"provider\":\"AWS\",\"providerAccountId\":\"\",\"name\":\"\"}";

        mockMvc.perform(post("/api/v1/organizations/" + organizationId + "/accounts")
                        .contentType(APPLICATION_JSON).content(invalidRequest))
                .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/v1/organizations/missing/accounts"))
                .andExpect(status().isNotFound());
    }

    @Test
    public void manuallyRefreshesAndReadsCachedDailyAwsCosts() throws Exception {
        String providerAccountId = "321098765432";
        String roleArn = "arn:aws:iam::" + providerAccountId + ":role/CloudMonitoringReadOnly";
        String cloudAccountId = createCloudAccount(providerAccountId, "Cost test", roleArn);
        LocalDate monthStart = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1);
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        String date = monthStart.toString();
        ResultByTime result = ResultByTime.builder()
                .timePeriod(DateInterval.builder().start(date).end(monthStart.plusDays(1).toString()).build())
                .total(Collections.singletonMap("UnblendedCost",
                        MetricValue.builder().amount("12.34").unit("USD").build()))
                .build();
        when(stsClient.getCallerIdentity())
                .thenReturn(GetCallerIdentityResponse.builder()
                        .account(providerAccountId)
                        .arn("arn:aws:sts::" + providerAccountId
                                + ":assumed-role/CloudMonitoringReadOnly/current-session")
                        .build());
        when(costExplorerClient.getCostAndUsage(any(GetCostAndUsageRequest.class)))
                .thenReturn(GetCostAndUsageResponse.builder().resultsByTime(result).build());

        mockMvc.perform(post("/api/v1/accounts/" + cloudAccountId + "/costs/refresh"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.metric", is("UnblendedCost")))
                .andExpect(jsonPath("$.startDate", is(monthStart.toString())))
                .andExpect(jsonPath("$.dailyCosts[0].date", is(date)))
                .andExpect(jsonPath("$.dailyCosts[0].amount").value(12.34))
                .andExpect(jsonPath("$.dailyCosts[0].currency", is("USD")));

        mockMvc.perform(get("/api/v1/accounts/" + cloudAccountId + "/costs/daily")
                        .param("start", date).param("end", today.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dailyCosts.length()", is(1)))
                .andExpect(jsonPath("$.dailyCosts[0].amount").value(12.34));

        org.mockito.ArgumentCaptor<GetCostAndUsageRequest> requestCaptor =
                org.mockito.ArgumentCaptor.forClass(GetCostAndUsageRequest.class);
        verify(costExplorerClient).getCostAndUsage(requestCaptor.capture());
        org.junit.jupiter.api.Assertions.assertEquals(Granularity.DAILY, requestCaptor.getValue().granularity());
        org.junit.jupiter.api.Assertions.assertTrue(
                requestCaptor.getValue().metrics().contains("UnblendedCost"));
        verify(stsClient, never()).assumeRole(any(AssumeRoleRequest.class));
    }

    @Test
    public void doesNotQueryCostExplorerWhenTargetRoleCannotBeAssumed() throws Exception {
        String cloudAccountId = createCloudAccount("456789012345", "Mismatched cost test");
        when(stsClient.getCallerIdentity())
                .thenReturn(GetCallerIdentityResponse.builder().account("999999999999").build());
        when(stsClient.assumeRole(any(AssumeRoleRequest.class)))
                .thenThrow(software.amazon.awssdk.services.sts.model.StsException.builder()
                        .message("Access denied").build());

        mockMvc.perform(post("/api/v1/accounts/" + cloudAccountId + "/costs/refresh"))
                .andExpect(status().isBadGateway());

        verify(costExplorerClient, never()).getCostAndUsage(any(GetCostAndUsageRequest.class));
    }

    @Test
    public void generatesOneBillingSnapshotPerAccountPerUtcDay() throws Exception {
        String providerAccountId = "567890123456";
        String cloudAccountId = createCloudAccount(providerAccountId, "Billing report test");
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        LocalDate currentMonthStart = today.withDayOfMonth(1);
        LocalDate previousMonthStart = today.minusMonths(1).withDayOfMonth(1);
        LocalDate sameTimeLastMonth = previousMonthStart.plusDays(
                Math.min(today.getDayOfMonth(), previousMonthStart.lengthOfMonth()) - 1L);
        ResultByTime firstPreviousDay = costResult(previousMonthStart,
                sameTimeLastMonth.equals(previousMonthStart) ? "15.10" : "5.10");
        when(stsClient.getCallerIdentity())
                .thenReturn(GetCallerIdentityResponse.builder().account(providerAccountId).build());
        when(costExplorerClient.getCostAndUsage(any(GetCostAndUsageRequest.class)))
                .thenReturn(GetCostAndUsageResponse.builder().resultsByTime(
                        firstPreviousDay,
                        sameTimeLastMonth.equals(previousMonthStart)
                                ? firstPreviousDay : costResult(sameTimeLastMonth, "10.00"),
                        costResult(currentMonthStart, "20.25")).build());
        when(costExplorerClient.getCostForecast(any(GetCostForecastRequest.class)))
                .thenReturn(GetCostForecastResponse.builder()
                        .total(MetricValue.builder().amount("42.75").unit("USD").build())
                        .build());

        String endpoint = "/api/v1/accounts/" + cloudAccountId + "/billing/reports";
        mockMvc.perform(post(endpoint))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.currentMonthCost").value(20.25))
                .andExpect(jsonPath("$.forecastedMonthEndCost").value(63.00))
                .andExpect(jsonPath("$.lastMonthCost").value(15.10))
                .andExpect(jsonPath("$.lastMonthToDateCost").value(15.10))
                .andExpect(jsonPath("$.reusedExisting", is(false)));

        mockMvc.perform(post(endpoint))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reusedExisting", is(true)))
                .andExpect(jsonPath("$.forecastedMonthEndCost").value(63.00));

        mockMvc.perform(get(endpoint))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()", is(1)))
                .andExpect(jsonPath("$[0].cloudAccountId", is(cloudAccountId)));

        verify(costExplorerClient, times(1)).getCostAndUsage(any(GetCostAndUsageRequest.class));
        ArgumentCaptor<GetCostForecastRequest> forecastRequest =
                ArgumentCaptor.forClass(GetCostForecastRequest.class);
        verify(costExplorerClient, times(1)).getCostForecast(forecastRequest.capture());
        assertEquals(today.plusDays(1).toString(), forecastRequest.getValue().timePeriod().start());
        assertEquals(currentMonthStart.plusMonths(1).toString(), forecastRequest.getValue().timePeriod().end());
    }

    private String createOrganization(String name) throws Exception {
        String request = objectMapper.writeValueAsString(java.util.Collections.singletonMap("name", name));
        String response = mockMvc.perform(post("/api/v1/organizations")
                        .contentType(APPLICATION_JSON).content(request))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        JsonNode json = objectMapper.readTree(response);
        return json.get("id").asText();
    }

    private String createCloudAccount(String providerAccountId, String name) throws Exception {
        return createCloudAccount(providerAccountId, name, null);
    }

    private String createCloudAccount(String providerAccountId, String name, String roleArn) throws Exception {
        String organizationId = createOrganization(name + " " + UUID.randomUUID());
        when(stsClient.getCallerIdentity())
                .thenReturn(GetCallerIdentityResponse.builder()
                        .account(providerAccountId)
                        .arn("arn:aws:sts::" + providerAccountId
                                + ":assumed-role/CloudMonitoringReadOnly/current-session")
                        .build());
        String request = "{\"provider\":\"AWS\",\"providerAccountId\":\""
                + providerAccountId + "\",\"name\":\"" + name + "\"";
        if (roleArn != null) {
            request += ",\"roleArn\":\"" + roleArn + "\"";
        }
        request += "}";
        String response = mockMvc.perform(post("/api/v1/organizations/" + organizationId + "/accounts")
                        .contentType(APPLICATION_JSON).content(request))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(response).get("id").asText();
    }

    private ResultByTime costResult(LocalDate date, String amount) {
        return ResultByTime.builder()
                .timePeriod(DateInterval.builder().start(date.toString()).end(date.plusDays(1).toString()).build())
                .total(Collections.singletonMap("UnblendedCost",
                        MetricValue.builder().amount(amount).unit("USD").build()))
                .build();
    }

    private AssumeRoleResponse assumeRoleResponse(String accountId) {
        return AssumeRoleResponse.builder()
                .assumedRoleUser(AssumedRoleUser.builder()
                        .arn("arn:aws:sts::" + accountId + ":assumed-role/CloudMonitoringReadOnly/test")
                        .assumedRoleId("AROATEST:test")
                        .build())
                .build();
    }
}
