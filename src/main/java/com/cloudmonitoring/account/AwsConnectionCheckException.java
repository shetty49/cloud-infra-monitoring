package com.cloudmonitoring.account;

public class AwsConnectionCheckException extends RuntimeException {

    public AwsConnectionCheckException(String message, Throwable cause) {
        super(message, cause);
    }
}
