package com.cloudmonitoring.account;

public class CloudAccountIdentityMismatchException extends RuntimeException {

    public CloudAccountIdentityMismatchException() {
        super("The entered AWS account ID does not match the account for the configured AWS credentials");
    }
}
