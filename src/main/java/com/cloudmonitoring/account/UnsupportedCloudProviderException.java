package com.cloudmonitoring.account;

public class UnsupportedCloudProviderException extends RuntimeException {

    public UnsupportedCloudProviderException(CloudProvider provider) {
        super("Account verification is not implemented for provider: " + provider);
    }
}
