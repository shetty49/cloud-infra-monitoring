package com.cloudmonitoring.activity;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.cloudtrail.model.Event;

@Component
public class CloudTrailLoginEventMapper {

    private static final Set<String> ROLE_ASSUMPTION_EVENTS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList("AssumeRole", "AssumeRoleWithSAML", "AssumeRoleWithWebIdentity")));
    private static final Set<String> SESSION_CREDENTIAL_EVENTS = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList("GetSessionToken", "GetFederationToken")));
    private static final String APP_ROLE_SESSION_PREFIX = "cloud-monitoring-";
    private static final String APP_USER_AGENT_MARKER = "cloud-monitoring";
    private static final Set<String> IDENTITY_EVENT_SOURCES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList("iam.amazonaws.com", "sso.amazonaws.com",
                    "sso-directory.amazonaws.com", "identitystore.amazonaws.com",
                    "organizations.amazonaws.com")));
    private static final Set<String> SECURITY_EVENT_SOURCES = Collections.unmodifiableSet(
            new HashSet<>(Arrays.asList("securityhub.amazonaws.com", "guardduty.amazonaws.com",
                    "inspector2.amazonaws.com", "wafv2.amazonaws.com", "waf.amazonaws.com",
                    "shield.amazonaws.com", "kms.amazonaws.com", "network-firewall.amazonaws.com")));

    private final ObjectMapper objectMapper;

    public CloudTrailLoginEventMapper(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    private String json(JsonNode node) {
        return node == null || node.isMissingNode() || node.isNull() ? null : node.toString();
    }

    public LoginActivityEvent map(String accountId, String accountName, String region, Event event)
            throws JsonProcessingException {
        if (event.eventTime() == null || event.eventId() == null || event.cloudTrailEvent() == null) {
            throw new IllegalArgumentException("CloudTrail returned an incomplete authentication event.");
        }

        JsonNode cloudTrailEvent = objectMapper.readTree(event.cloudTrailEvent());
        String eventName = event.eventName() == null
                ? text(cloudTrailEvent, "eventName") : event.eventName();
        String eventSource = event.eventSource() == null
                ? text(cloudTrailEvent, "eventSource") : event.eventSource();
        if (eventName == null) {
            throw new IllegalArgumentException("CloudTrail returned an event without an event name.");
        }

        JsonNode identity = cloudTrailEvent.path("userIdentity");
        String identityType = text(identity, "type");
        String identityArn = text(identity, "arn");
        String principalId = text(identity, "principalId");
        JsonNode sessionIssuer = identity.path("sessionContext").path("sessionIssuer");
        String roleArn = text(sessionIssuer, "arn");
        String roleName = text(sessionIssuer, "userName");
        if (roleName == null) {
            roleName = roleNameFromArn(roleArn);
        }
        if (roleName == null) {
            roleName = assumedRoleNameFromArn(identityArn);
        }
        String requestedRoleArn = text(cloudTrailEvent.path("requestParameters"), "roleArn");
        if (ROLE_ASSUMPTION_EVENTS.contains(eventName) && requestedRoleArn != null) {
            roleArn = requestedRoleArn;
            roleName = roleNameFromArn(requestedRoleArn);
        }

        String username = text(identity, "userName");
        if (username == null) {
            username = event.username();
        }
        if (username == null) {
            username = identityType != null && "Root".equalsIgnoreCase(identityType) ? "root" : principalId;
        }
        if (username == null) {
            username = identityArn == null ? "Unknown" : identityArn;
        }

        String result = result(cloudTrailEvent, eventName);
        String userAgent = text(cloudTrailEvent, "userAgent");
        String roleSessionName = text(cloudTrailEvent.path("requestParameters"), "roleSessionName");
        boolean appGenerated = isAppGenerated(roleSessionName, userAgent);
        String activityType = activityType(eventName);
        boolean loginEvent = isLoginEvent(eventName);
        String origin = appGenerated ? "Cloud Monitoring app"
                : "ConsoleLogin".equals(eventName) ? "AWS Console" : "Other AWS client";
        JsonNode resources = cloudTrailEvent.path("resources");
        JsonNode firstResource = resources.isArray() && resources.size() > 0
                ? resources.get(0) : objectMapper.createObjectNode();
        String category = loginEvent ? "Sign-ins" : category(eventSource, eventName);

        return new LoginActivityEvent(accountId + ":" + region + ":" + event.eventId(),
                event.eventId(), accountId, accountName, region, event.eventTime(), activityType,
                eventName, eventSource, category, username, identityType, identityArn, roleName, roleArn, result,
                text(cloudTrailEvent, "sourceIPAddress"), userAgent, origin, loginEvent,
                text(firstResource, "resourceName"), text(firstResource, "resourceType"),
                text(firstResource, "ARN"), json(cloudTrailEvent.path("requestParameters")),
                json(cloudTrailEvent.path("responseElements")), text(cloudTrailEvent, "errorCode"),
                text(cloudTrailEvent, "errorMessage"),
                text(identity.path("sessionContext"), "sourceIdentity"));
    }

    private String category(String eventSource, String eventName) {
        if (IDENTITY_EVENT_SOURCES.contains(eventSource)) {
            return "Identity & access";
        }
        if (SECURITY_EVENT_SOURCES.contains(eventSource)
                || ("ec2.amazonaws.com".equals(eventSource)
                        && eventName != null
                        && (eventName.contains("SecurityGroup")
                                || eventName.contains("NetworkAcl")
                                || eventName.contains("NetworkFirewall")
                                || eventName.contains("Vpc")
                                || eventName.contains("RouteTable")))) {
            return "Security & network";
        }
        return "Resources";
    }

    public boolean supportsEvent(String eventName) {
        return isLoginEvent(eventName);
    }

    public boolean supportsEvent(Event event) throws JsonProcessingException {
        JsonNode cloudTrailEvent = event.cloudTrailEvent() == null
                ? null : objectMapper.readTree(event.cloudTrailEvent());
        String eventName = event.eventName() == null && cloudTrailEvent != null
                ? text(cloudTrailEvent, "eventName") : event.eventName();
        if (isLoginEvent(eventName)) {
            return true;
        }
        return cloudTrailEvent != null
                && "false".equalsIgnoreCase(text(cloudTrailEvent, "readOnly"));
    }

    private boolean isLoginEvent(String eventName) {
        return "ConsoleLogin".equals(eventName)
                || ROLE_ASSUMPTION_EVENTS.contains(eventName)
                || SESSION_CREDENTIAL_EVENTS.contains(eventName);
    }

    private String result(JsonNode cloudTrailEvent, String eventName) {
        if (cloudTrailEvent.hasNonNull("errorCode") || cloudTrailEvent.hasNonNull("errorMessage")) {
            return "FAILURE";
        }

        if ("ConsoleLogin".equals(eventName)) {
            String loginResult = text(cloudTrailEvent.path("responseElements"), "ConsoleLogin");
            if ("Success".equalsIgnoreCase(loginResult)) {
                return "SUCCESS";
            }
            if ("Failure".equalsIgnoreCase(loginResult)) {
                return "FAILURE";
            }
            return "UNKNOWN";
        }

        return "SUCCESS";
    }

    private String activityType(String eventName) {
        if ("ConsoleLogin".equals(eventName)) {
            return "Console sign-in";
        }
        if (ROLE_ASSUMPTION_EVENTS.contains(eventName)) {
            return "Role assumption";
        }
        if (SESSION_CREDENTIAL_EVENTS.contains(eventName)) {
            return "Session credentials";
        }
        return eventName;
    }

    private boolean isAppGenerated(String roleSessionName, String userAgent) {
        return (roleSessionName != null && roleSessionName.startsWith(APP_ROLE_SESSION_PREFIX))
                || (userAgent != null && userAgent.toLowerCase(java.util.Locale.ROOT)
                        .contains(APP_USER_AGENT_MARKER));
    }

    private String text(JsonNode node, String field) {
        String value = node.path(field).asText(null);
        return value == null || value.trim().isEmpty() ? null : value;
    }

    private String roleNameFromArn(String roleArn) {
        if (roleArn == null) {
            return null;
        }
        int separator = roleArn.lastIndexOf('/');
        return separator >= 0 ? roleArn.substring(separator + 1) : roleArn;
    }

    private String assumedRoleNameFromArn(String identityArn) {
        if (identityArn == null) {
            return null;
        }
        String marker = ":assumed-role/";
        int start = identityArn.indexOf(marker);
        if (start < 0) {
            return null;
        }
        String resource = identityArn.substring(start + marker.length());
        int separator = resource.indexOf('/');
        return separator >= 0 ? resource.substring(0, separator) : resource;
    }
}
