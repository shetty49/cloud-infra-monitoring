package com.cloudmonitoring.activity;

import java.time.Instant;

public class LoginActivityEvent {

    private final String id;
    private final String eventId;
    private final String accountId;
    private final String accountName;
    private final String region;
    private final Instant eventTime;
    private final String activityType;
    private final String eventName;
    private final String eventSource;
    private final String category;
    private final String username;
    private final String identityType;
    private final String identityArn;
    private final String roleName;
    private final String roleArn;
    private final String result;
    private final String sourceIpAddress;
    private final String userAgent;
    private final String origin;
    private final boolean notificationEligible;
    private final String resourceName;
    private final String resourceType;
    private final String resourceArn;
    private final String requestParameters;
    private final String responseElements;
    private final String errorCode;
    private final String errorMessage;
    private final String sourceIdentity;

    public LoginActivityEvent(String id, String eventId, String accountId, String accountName, String region,
                              Instant eventTime, String activityType, String eventName, String eventSource,
                              String category,
                              String username, String identityType, String identityArn, String roleName,
                              String roleArn, String result, String sourceIpAddress, String userAgent,
                              String origin, boolean notificationEligible, String resourceName,
                              String resourceType, String resourceArn, String requestParameters,
                              String responseElements, String errorCode, String errorMessage,
                              String sourceIdentity) {
        this.id = id;
        this.eventId = eventId;
        this.accountId = accountId;
        this.accountName = accountName;
        this.region = region;
        this.eventTime = eventTime;
        this.activityType = activityType;
        this.eventName = eventName;
        this.eventSource = eventSource;
        this.category = category;
        this.username = username;
        this.identityType = identityType;
        this.identityArn = identityArn;
        this.roleName = roleName;
        this.roleArn = roleArn;
        this.result = result;
        this.sourceIpAddress = sourceIpAddress;
        this.userAgent = userAgent;
        this.origin = origin;
        this.notificationEligible = notificationEligible;
        this.resourceName = resourceName;
        this.resourceType = resourceType;
        this.resourceArn = resourceArn;
        this.requestParameters = requestParameters;
        this.responseElements = responseElements;
        this.errorCode = errorCode;
        this.errorMessage = errorMessage;
        this.sourceIdentity = sourceIdentity;
    }

    public String getId() {
        return id;
    }

    public String getEventId() {
        return eventId;
    }

    public String getAccountId() {
        return accountId;
    }

    public String getAccountName() {
        return accountName;
    }

    public String getRegion() {
        return region;
    }

    public Instant getEventTime() {
        return eventTime;
    }

    public String getActivityType() {
        return activityType;
    }

    public String getEventName() {
        return eventName;
    }

    public String getEventSource() {
        return eventSource;
    }

    public String getCategory() {
        return category;
    }

    public String getUsername() {
        return username;
    }

    public String getIdentityType() {
        return identityType;
    }

    public String getIdentityArn() {
        return identityArn;
    }

    public String getRoleName() {
        return roleName;
    }

    public String getRoleArn() {
        return roleArn;
    }

    public String getResult() {
        return result;
    }

    public String getSourceIpAddress() {
        return sourceIpAddress;
    }

    public String getUserAgent() {
        return userAgent;
    }

    public String getOrigin() {
        return origin;
    }

    public boolean isNotificationEligible() {
        return notificationEligible;
    }

    public String getResourceName() {
        return resourceName;
    }

    public String getResourceType() {
        return resourceType;
    }

    public String getResourceArn() {
        return resourceArn;
    }

    public String getRequestParameters() {
        return requestParameters;
    }

    public String getResponseElements() {
        return responseElements;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public String getSourceIdentity() {
        return sourceIdentity;
    }
}
