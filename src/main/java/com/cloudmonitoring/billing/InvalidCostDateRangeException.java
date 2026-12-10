package com.cloudmonitoring.billing;

public class InvalidCostDateRangeException extends RuntimeException {

    public InvalidCostDateRangeException(String message) {
        super(message);
    }
}
