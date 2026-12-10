package com.cloudmonitoring.account;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider;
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
    public ProfileCredentialsProvider awsCredentialsProvider(
            @Value("${cloud-monitoring.aws.credentials-profile:cloud-monitoring-java-login-sdk}")
                    String profileName) {
        return ProfileCredentialsProvider.builder()
                .profileName(profileName)
                .build();
    }

    @Bean(destroyMethod = "close")
    public StsClient stsClient(@Value("${cloud-monitoring.aws.region}") String region,
                               ProfileCredentialsProvider awsCredentialsProvider) {
        return StsClient.builder()
                .region(Region.of(region))
                .credentialsProvider(awsCredentialsProvider)
                .overrideConfiguration(ClientOverrideConfiguration.builder()
                        .putAdvancedOption(SdkAdvancedClientOption.USER_AGENT_PREFIX, "cloud-monitoring")
                        .build())
                .httpClientBuilder(UrlConnectionHttpClient.builder())
                .build();
    }

    @Bean(destroyMethod = "close")
    public CostExplorerClient costExplorerClient(ProfileCredentialsProvider awsCredentialsProvider) {
        return CostExplorerClient.builder()
                .region(Region.US_EAST_1)
                .credentialsProvider(awsCredentialsProvider)
                .httpClientBuilder(UrlConnectionHttpClient.builder())
                .build();
    }

    @Bean(destroyMethod = "close")
    public FreeTierClient freeTierClient(ProfileCredentialsProvider awsCredentialsProvider) {
        return FreeTierClient.builder()
                .region(Region.US_EAST_1)
                .credentialsProvider(awsCredentialsProvider)
                .httpClientBuilder(UrlConnectionHttpClient.builder())
                .build();
    }

    @Bean(destroyMethod = "close")
    public ResourceExplorer2Client resourceExplorer2Client(
            @Value("${cloud-monitoring.aws.resource-explorer.region:${cloud-monitoring.aws.region:us-east-1}}")
                    String region,
            ProfileCredentialsProvider awsCredentialsProvider) {
        return ResourceExplorer2Client.builder()
                .region(Region.of(region))
                .credentialsProvider(awsCredentialsProvider)
                .httpClientBuilder(UrlConnectionHttpClient.builder())
                .build();
    }
}
