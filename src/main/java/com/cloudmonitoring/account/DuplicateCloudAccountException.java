package com.cloudmonitoring.account;

public class DuplicateCloudAccountException extends RuntimeException {

    public DuplicateCloudAccountException(CloudProvider provider, String providerAccountId) {
        super("Cloud account is already registered: " + provider + " " + providerAccountId);
    }
}
