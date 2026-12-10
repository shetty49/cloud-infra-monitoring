package com.cloudmonitoring.billing;

public class InvalidBillingHistoryLimitException extends RuntimeException {

    public InvalidBillingHistoryLimitException(String message) {
        super(message);
    }
}
