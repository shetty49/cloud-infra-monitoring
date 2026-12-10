package com.cloudmonitoring.activity;

public class InvalidLoginActivityLimitException extends RuntimeException {

    public InvalidLoginActivityLimitException(String message) {
        super(message);
    }
}
