package com.cloudmonitoring.api;

import com.cloudmonitoring.account.DuplicateCloudAccountException;
import com.cloudmonitoring.account.AwsConnectionCheckException;
import com.cloudmonitoring.account.CloudAccountIdentityMismatchException;
import com.cloudmonitoring.account.UnsupportedCloudProviderException;
import com.cloudmonitoring.activity.InvalidLoginActivityLimitException;
import com.cloudmonitoring.billing.AwsCostQueryException;
import com.cloudmonitoring.billing.AwsFreeTierQueryException;
import com.cloudmonitoring.billing.InvalidBillingHistoryLimitException;
import com.cloudmonitoring.billing.InvalidCostDateRangeException;
import com.cloudmonitoring.inventory.InvalidResourceSearchException;
import com.cloudmonitoring.inventory.ResourceInventoryQueryException;
import com.cloudmonitoring.organization.ResourceNotFoundException;
import java.util.Collections;
import java.util.Map;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class ApiExceptionHandler {

    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<Map<String, String>> handleNotFound(ResourceNotFoundException exception) {
        return error(HttpStatus.NOT_FOUND, exception.getMessage());
    }

    @ExceptionHandler({DuplicateCloudAccountException.class, DataIntegrityViolationException.class})
    public ResponseEntity<Map<String, String>> handleConflict(RuntimeException exception) {
        String message = exception instanceof DuplicateCloudAccountException
                ? exception.getMessage()
                : "Cloud account conflicts with an existing registry entry";
        return error(HttpStatus.CONFLICT, message);
    }

    @ExceptionHandler(CloudAccountIdentityMismatchException.class)
    public ResponseEntity<Map<String, String>> handleIdentityMismatch(
            CloudAccountIdentityMismatchException exception) {
        return error(HttpStatus.CONFLICT, exception.getMessage());
    }

    @ExceptionHandler(UnsupportedCloudProviderException.class)
    public ResponseEntity<Map<String, String>> handleUnsupportedProvider(
            UnsupportedCloudProviderException exception) {
        return error(HttpStatus.BAD_REQUEST, exception.getMessage());
    }

    @ExceptionHandler(AwsConnectionCheckException.class)
    public ResponseEntity<Map<String, String>> handleAwsConnectionFailure(AwsConnectionCheckException exception) {
        return error(HttpStatus.BAD_GATEWAY, exception.getMessage());
    }

    @ExceptionHandler(InvalidCostDateRangeException.class)
    public ResponseEntity<Map<String, String>> handleInvalidCostDateRange(InvalidCostDateRangeException exception) {
        return error(HttpStatus.BAD_REQUEST, exception.getMessage());
    }

    @ExceptionHandler(InvalidBillingHistoryLimitException.class)
    public ResponseEntity<Map<String, String>> handleInvalidBillingHistoryLimit(
            InvalidBillingHistoryLimitException exception) {
        return error(HttpStatus.BAD_REQUEST, exception.getMessage());
    }

    @ExceptionHandler(InvalidLoginActivityLimitException.class)
    public ResponseEntity<Map<String, String>> handleInvalidLoginActivityLimit(
            InvalidLoginActivityLimitException exception) {
        return error(HttpStatus.BAD_REQUEST, exception.getMessage());
    }

    @ExceptionHandler(AwsCostQueryException.class)
    public ResponseEntity<Map<String, String>> handleAwsCostQueryFailure(AwsCostQueryException exception) {
        return error(HttpStatus.BAD_GATEWAY, exception.getMessage());
    }

    @ExceptionHandler(AwsFreeTierQueryException.class)
    public ResponseEntity<Map<String, String>> handleAwsFreeTierQueryFailure(
            AwsFreeTierQueryException exception) {
        return error(HttpStatus.BAD_GATEWAY, exception.getMessage());
    }

    @ExceptionHandler(InvalidResourceSearchException.class)
    public ResponseEntity<Map<String, String>> handleInvalidResourceSearch(
            InvalidResourceSearchException exception) {
        return error(HttpStatus.BAD_REQUEST, exception.getMessage());
    }

    @ExceptionHandler(ResourceInventoryQueryException.class)
    public ResponseEntity<Map<String, String>> handleResourceInventoryQueryFailure(
            ResourceInventoryQueryException exception) {
        return error(HttpStatus.BAD_GATEWAY, exception.getMessage());
    }

    private ResponseEntity<Map<String, String>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status).body(Collections.singletonMap("message", message));
    }
}
