package com.cloudmonitoring.architecture;

import software.amazon.awssdk.core.interceptor.Context;
import software.amazon.awssdk.core.interceptor.ExecutionAttribute;
import software.amazon.awssdk.core.interceptor.ExecutionAttributes;
import software.amazon.awssdk.core.interceptor.ExecutionInterceptor;
import software.amazon.awssdk.core.interceptor.SdkExecutionAttribute;

public class AwsEndpointExecutionInterceptor implements ExecutionInterceptor {

    private static final ExecutionAttribute<String> RECORDED_ENDPOINT_KEY =
            new ExecutionAttribute<>("cloud-monitoring-recorded-endpoint-key");

    private final AwsNetworkFlowRecorder recorder;

    public AwsEndpointExecutionInterceptor(AwsNetworkFlowRecorder recorder) {
        this.recorder = recorder;
    }

    @Override
    public void beforeTransmission(Context.BeforeTransmission context,
                                   ExecutionAttributes executionAttributes) {
        String endpointKey = recorder.recordAttempt(
                executionAttributes.getAttribute(SdkExecutionAttribute.SERVICE_NAME),
                executionAttributes.getAttribute(SdkExecutionAttribute.OPERATION_NAME),
                context.httpRequest().getUri());
        if (endpointKey != null) {
            executionAttributes.putAttribute(RECORDED_ENDPOINT_KEY, endpointKey);
        }
    }

    @Override
    public void afterExecution(Context.AfterExecution context,
                               ExecutionAttributes executionAttributes) {
        int status = context.httpResponse().statusCode();
        recorder.recordSuccess(
                executionAttributes.getAttribute(RECORDED_ENDPOINT_KEY),
                status);
    }

    @Override
    public void onExecutionFailure(Context.FailedExecution context,
                                   ExecutionAttributes executionAttributes) {
        Integer status = context.httpResponse()
                .map(response -> response.statusCode())
                .orElse(null);
        Throwable exception = context.exception();
        recorder.recordFailure(
                executionAttributes.getAttribute(RECORDED_ENDPOINT_KEY),
                status,
                exception == null ? null : exception.getClass().getSimpleName());
    }
}
