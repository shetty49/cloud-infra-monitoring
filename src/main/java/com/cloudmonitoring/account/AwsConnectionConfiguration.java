package com.cloudmonitoring.account;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProviderChain;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider;
import com.cloudmonitoring.architecture.AwsEndpointExecutionInterceptor;
import com.cloudmonitoring.architecture.AwsNetworkFlowRecorder;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.core.client.config.SdkAdvancedClientOption;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.costexplorer.CostExplorerClient;
import software.amazon.awssdk.services.freetier.FreeTierClient;
import software.amazon.awssdk.services.resourceexplorer2.ResourceExplorer2Client;
import software.amazon.awssdk.services.sts.StsClient;

@Configuration
public class AwsConnectionConfiguration {

    @Bean
    public AwsLoginProcessLauncher awsLoginProcessLauncher() {
        return command -> new ProcessBuilder(command).redirectErrorStream(true).start();
    }

    @Bean(destroyMethod = "close")
    public AwsCredentialsProviderChain awsCredentialsProvider(
            @Value("${cloud-monitoring.aws.credentials-profile:cloud-monitoring-java-login-sdk}")
                    String profileName) {
        // Local runs use the sign-in profile; on EC2/containers the profile is absent, so the chain
        // falls through to environment variables or the instance/task role.
        return AwsCredentialsProviderChain.builder()
                .credentialsProviders(
                        ProfileCredentialsProvider.builder().profileName(profileName).build(),
                        DefaultCredentialsProvider.create())
                .build();
    }

    @Bean
    public ClientOverrideConfiguration awsClientOverrideConfiguration(
            AwsNetworkFlowRecorder networkFlowRecorder) {
        return ClientOverrideConfiguration.builder()
                .putAdvancedOption(SdkAdvancedClientOption.USER_AGENT_PREFIX, "cloud-monitoring")
                .addExecutionInterceptor(new AwsEndpointExecutionInterceptor(networkFlowRecorder))
                .build();
    }

    @Bean(destroyMethod = "close")
    public StsClient stsClient(@Value("${cloud-monitoring.aws.region}") String region,
                               AwsCredentialsProviderChain awsCredentialsProvider,
                               ClientOverrideConfiguration awsClientOverrideConfiguration) {
        return StsClient.builder()
                .region(Region.of(region))
                .credentialsProvider(awsCredentialsProvider)
                .overrideConfiguration(awsClientOverrideConfiguration)
                .httpClientBuilder(UrlConnectionHttpClient.builder())
                .build();
    }

    @Bean(destroyMethod = "close")
    public CostExplorerClient costExplorerClient(AwsCredentialsProviderChain awsCredentialsProvider,
                                                 ClientOverrideConfiguration awsClientOverrideConfiguration) {
        return CostExplorerClient.builder()
                .region(Region.US_EAST_1)
                .credentialsProvider(awsCredentialsProvider)
                .overrideConfiguration(awsClientOverrideConfiguration)
                .httpClientBuilder(UrlConnectionHttpClient.builder())
                .build();
    }

    @Bean(destroyMethod = "close")
    public FreeTierClient freeTierClient(AwsCredentialsProviderChain awsCredentialsProvider,
                                         ClientOverrideConfiguration awsClientOverrideConfiguration) {
        return FreeTierClient.builder()
                .region(Region.US_EAST_1)
                .credentialsProvider(awsCredentialsProvider)
                .overrideConfiguration(awsClientOverrideConfiguration)
                .httpClientBuilder(UrlConnectionHttpClient.builder())
                .build();
    }

    @Bean(destroyMethod = "close")
    public ResourceExplorer2Client resourceExplorer2Client(
            @Value("${cloud-monitoring.aws.resource-explorer.region:${cloud-monitoring.aws.region:us-east-1}}")
                    String region,
            AwsCredentialsProviderChain awsCredentialsProvider,
            ClientOverrideConfiguration awsClientOverrideConfiguration) {
        return ResourceExplorer2Client.builder()
                .region(Region.of(region))
                .credentialsProvider(awsCredentialsProvider)
                .overrideConfiguration(awsClientOverrideConfiguration)
                .httpClientBuilder(UrlConnectionHttpClient.builder())
                .build();
    }
}
