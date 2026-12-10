package com.cloudmonitoring.inventory;

import com.cloudmonitoring.account.AwsAccountRoleService;
import com.cloudmonitoring.account.CloudAccount;
import com.cloudmonitoring.account.CloudAccountService;
import com.cloudmonitoring.account.CloudProvider;
import com.cloudmonitoring.organization.Organization;
import java.time.Instant;
import java.util.Collections;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.resourceexplorer2.ResourceExplorer2Client;
import software.amazon.awssdk.services.resourceexplorer2.model.AccessDeniedException;
import software.amazon.awssdk.services.resourceexplorer2.model.Resource;
import software.amazon.awssdk.services.resourceexplorer2.model.ResourceCount;
import software.amazon.awssdk.services.resourceexplorer2.model.SearchRequest;
import software.amazon.awssdk.services.resourceexplorer2.model.SearchResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class ResourceInventoryServiceTest {

    private CloudAccount account;
    private CloudAccountService accountService;
    private AwsAccountRoleService roleService;
    private ResourceExplorer2Client client;
    private ResourceInventoryService service;

    @BeforeEach
    public void setUp() {
        account = new CloudAccount(new Organization("Engineering"), CloudProvider.AWS,
                "123456789012", "Production", null);
        accountService = mock(CloudAccountService.class);
        roleService = mock(AwsAccountRoleService.class);
        AwsAccountRoleService.ResourceExplorerSession session =
                mock(AwsAccountRoleService.ResourceExplorerSession.class);
        client = mock(ResourceExplorer2Client.class);
        when(accountService.findById(account.getId())).thenReturn(account);
        when(roleService.openResourceExplorerSession(account)).thenReturn(session);
        when(session.getClient()).thenReturn(client);
        service = new ResourceInventoryService(accountService, roleService, "us-east-1");
    }

    @Test
    public void mapsSearchResultsPaginatesAndCachesByQuery() {
        when(client.search(any(SearchRequest.class)))
                .thenReturn(SearchResponse.builder()
                        .resources(resource("arn:aws:ec2:us-east-1:123456789012:instance/i-1",
                                "ec2", "ec2:instance", "us-east-1"))
                        .nextToken("next-page")
                        .count(ResourceCount.builder().totalResources(2L).complete(true).build())
                        .viewArn("arn:aws:resource-explorer-2:us-east-1:123456789012:view/default/1")
                        .build(),
                        SearchResponse.builder()
                                .resources(resource("arn:aws:s3:::example-bucket",
                                        "s3", "s3:bucket", "global"))
                                .count(ResourceCount.builder().totalResources(2L).complete(true).build())
                                .build());

        ResourceInventoryService.ResourceInventoryResponse response =
                service.search(account.getId(), " service:ec2 ", false);

        assertEquals("service:ec2", response.getQuery());
        assertEquals(2, response.getResources().size());
        assertEquals("ec2:instance", response.getResources().get(0).getResourceType());
        assertEquals("us-east-1", response.getSearchRegion());
        assertEquals(2L, response.getTotalResources());
        assertTrue(response.getCountComplete());
        assertEquals("arn:aws:resource-explorer-2:us-east-1:123456789012:view/default/1",
                response.getViewArn());

        ResourceInventoryService.ResourceInventoryResponse cached =
                service.search(account.getId(), "service:ec2", false);
        assertTrue(cached.isCached());
        verify(client, times(2)).search(any(SearchRequest.class));
    }

    @Test
    public void reportsResourceExplorerAccessDeniedWithRequiredPermission() {
        when(client.search(any(SearchRequest.class)))
                .thenThrow(AccessDeniedException.builder()
                        .statusCode(403)
                        .message("Access denied")
                        .build());

        ResourceInventoryQueryException exception = assertThrows(ResourceInventoryQueryException.class,
                () -> service.search(account.getId(), "*", true));

        assertTrue(exception.getMessage().contains("resource-explorer-2:Search"));
    }

    @Test
    public void marksResultsTruncatedWhenResourceExplorerReportsMoreMatchesThanFetched() {
        when(client.search(any(SearchRequest.class)))
                .thenReturn(SearchResponse.builder()
                        .resources(resource("arn:aws:s3:::example-bucket",
                                "s3", "s3:bucket", "global"))
                        .count(ResourceCount.builder().totalResources(1500L).complete(true).build())
                        .build());

        ResourceInventoryService.ResourceInventoryResponse response =
                service.search(account.getId(), "*", false);

        assertTrue(response.isTruncated());
        assertEquals(1500L, response.getTotalResources());
    }

    @Test
    public void rejectsOverlongQueryBeforeCallingAws() {
        String query = String.join("", Collections.nCopies(1281, "x"));

        assertThrows(InvalidResourceSearchException.class,
                () -> service.search(account.getId(), query, false));
    }

    private Resource resource(String arn, String service, String type, String region) {
        return Resource.builder()
                .arn(arn)
                .owningAccountId("123456789012")
                .service(service)
                .resourceType(type)
                .region(region)
                .lastReportedAt(Instant.parse("2026-12-08T09:00:00Z"))
                .build();
    }
}
