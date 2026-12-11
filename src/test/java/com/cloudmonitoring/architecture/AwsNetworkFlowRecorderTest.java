package com.cloudmonitoring.architecture;

import java.net.URI;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.interceptor.Context;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.http.SdkHttpResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class AwsNetworkFlowRecorderTest {

    @Test
    public void interceptorRecordsSuccessfulAwsResponse() {
        AwsNetworkFlowRecorder recorder = mock(AwsNetworkFlowRecorder.class);
        Context.AfterExecution context = mock(Context.AfterExecution.class);
        when(context.httpResponse()).thenReturn(SdkHttpResponse.builder().statusCode(200).build());

        new AwsEndpointExecutionInterceptor(recorder).afterExecution(context, new ExecutionAttributes());

        verify(recorder).recordSuccess(null, 200);
    }

    @Test
    public void recordsEndpointOutcomeWithoutExposingRequestPathOrQuery() {
        AwsNetworkFlowRecorder recorder = new AwsNetworkFlowRecorder();
        String key;
        try (AwsNetworkFlowRecorder.AccountScope ignored = recorder.forAccount("local-account-1")) {
            key = recorder.recordAttempt("sts", "GetCallerIdentity",
                    URI.create("https://localhost/sensitive/path?token=must-not-be-recorded"));
            recorder.recordSuccess(key, 200);
        }

        AwsNetworkFlowRecorder.NetworkSnapshot snapshot =
                recorder.snapshot("local-account-1", "Production", "AWS",
                        "127.0.0.1", 8080, false);

        assertEquals("LOOPBACK_ONLY", snapshot.getListenerScope());
        assertFalse(snapshot.isAllowRulesAvailable());
        assertFalse(snapshot.isVpcRouteTablesAvailable());
        assertEquals(1, snapshot.getEndpoints().size());
        AwsNetworkFlowRecorder.EndpointSnapshot endpoint = snapshot.getEndpoints().get(0);
        assertEquals("sts", endpoint.getService());
        assertEquals("localhost", endpoint.getHost());
        assertEquals(443, endpoint.getPort());
        assertEquals("SUCCESS", endpoint.getLastOutcome());
        assertEquals(Integer.valueOf(200), endpoint.getLastHttpStatus());
        assertEquals(1, endpoint.getAttemptCount());
        assertEquals("GetCallerIdentity", endpoint.getOperations().get(0));
    }

    @Test
    public void distinguishesHttpFailureFromTransportFailure() {
        AwsNetworkFlowRecorder recorder = new AwsNetworkFlowRecorder();
        try (AwsNetworkFlowRecorder.AccountScope ignored = recorder.forAccount("local-account-1")) {
            String key = recorder.recordAttempt("sts", "AssumeRole",
                    URI.create("https://localhost:8443/"));
            recorder.recordFailure(key, 403, "SdkServiceException");
        }

        AwsNetworkFlowRecorder.EndpointSnapshot endpoint =
                recorder.snapshot("local-account-1", "Production", "AWS",
                        "localhost", 8080, false).getEndpoints().get(0);
        assertEquals("HTTP_ERROR", endpoint.getLastOutcome());
        assertEquals(Integer.valueOf(403), endpoint.getLastHttpStatus());
        assertNull(endpoint.getTransportErrorType());
    }

    @Test
    public void keepsSameEndpointObservationsSeparateByLocalAccount() {
        AwsNetworkFlowRecorder recorder = new AwsNetworkFlowRecorder();
        URI endpoint = URI.create("https://localhost/");
        String productionKey;
        try (AwsNetworkFlowRecorder.AccountScope ignored = recorder.forAccount("production-id")) {
            productionKey = recorder.recordAttempt("sts", "AssumeRole", endpoint);
            recorder.recordSuccess(productionKey, 200);
        }
        try (AwsNetworkFlowRecorder.AccountScope ignored = recorder.forAccount("sandbox-id")) {
            String sandboxKey = recorder.recordAttempt("sts", "GetCallerIdentity", endpoint);
            recorder.recordSuccess(sandboxKey, 200);
        }

        AwsNetworkFlowRecorder.NetworkSnapshot production =
                recorder.snapshot("production-id", "Production", "AWS",
                        "127.0.0.1", 8080, false);
        AwsNetworkFlowRecorder.NetworkSnapshot sandbox =
                recorder.snapshot("sandbox-id", "Sandbox", "AWS",
                        "127.0.0.1", 8080, false);

        assertEquals(1, production.getEndpoints().size());
        assertEquals("AssumeRole", production.getEndpoints().get(0).getOperations().get(0));
        assertEquals(1, sandbox.getEndpoints().size());
        assertEquals("GetCallerIdentity", sandbox.getEndpoints().get(0).getOperations().get(0));
    }
}
