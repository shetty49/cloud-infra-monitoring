package com.cloudmonitoring.account;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import javax.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.sts.StsClient;
import software.amazon.awssdk.services.sts.model.GetCallerIdentityResponse;
import software.amazon.awssdk.services.sts.model.StsException;

@Service
public class AwsCliLoginService {

    private static final Pattern PROFILE_NAME_PATTERN = Pattern.compile("[A-Za-z0-9._-]{1,64}");
    private static final long LOGIN_TIMEOUT_MINUTES = 10;

    private final StsClient stsClient;
    private final AwsLoginProcessLauncher processLauncher;
    private final String loginProfile;
    private final String region;
    private final String serverAddress;

    private volatile LoginStatus loginStatus =
            new LoginStatus("NOT_STARTED", "Sign in to AWS to verify account access.", null, null);
    private Process activeProcess;

    public AwsCliLoginService(StsClient stsClient, AwsLoginProcessLauncher processLauncher,
                              @Value("${cloud-monitoring.aws.login-profile:cloud-monitoring-java-login}")
                                      String loginProfile,
                              @Value("${cloud-monitoring.aws.region:us-east-1}") String region,
                              @Value("${server.address:127.0.0.1}") String serverAddress) {
        this.stsClient = stsClient;
        this.processLauncher = processLauncher;
        if (loginProfile == null || !PROFILE_NAME_PATTERN.matcher(loginProfile).matches()) {
            throw new IllegalArgumentException("cloud-monitoring.aws.login-profile must be a valid profile name");
        }
        this.loginProfile = loginProfile;
        this.region = region;
        this.serverAddress = serverAddress;
    }

    public boolean isAvailable() {
        return isLoopbackAddress(serverAddress);
    }

    public synchronized LoginStatus startLogin() {
        if (!isLoopbackAddress(serverAddress)) {
            throw new AwsConnectionCheckException(
                    "App-initiated AWS sign-in is available only when the application binds to localhost.", null);
        }
        if (activeProcess != null) {
            if (activeProcess.isAlive()) {
                return loginStatus;
            }
            activeProcess = null;
        }

        List<String> command = Arrays.asList(
                "aws", "login", "--profile", loginProfile, "--region", region);
        try {
            activeProcess = processLauncher.start(command);
        } catch (IOException exception) {
            loginStatus = new LoginStatus("FAILED",
                    "Could not start AWS CLI login. Confirm AWS CLI v2.32.0 or later is installed and on PATH.",
                    null, null);
            throw new AwsConnectionCheckException(loginStatus.getMessage(), exception);
        }

        Process process = activeProcess;
        loginStatus = new LoginStatus("AUTHENTICATING",
                "Complete AWS sign-in in the browser, including MFA if prompted.", null, null);
        Thread monitor = new Thread(() -> monitorLogin(process), "cloud-monitoring-aws-login");
        monitor.setDaemon(true);
        monitor.start();
        return loginStatus;
    }

    public LoginStatus getStatus() {
        return loginStatus;
    }

    private void monitorLogin(Process process) {
        AtomicReference<IOException> outputError = new AtomicReference<>();
        Thread outputReader = new Thread(() -> discardOutput(process, outputError),
                "cloud-monitoring-aws-login-output");
        outputReader.setDaemon(true);
        outputReader.start();

        try {
            if (!process.waitFor(LOGIN_TIMEOUT_MINUTES, TimeUnit.MINUTES)) {
                process.destroy();
                complete(process, new LoginStatus("FAILED",
                        "AWS sign-in timed out. Start sign-in again and complete the browser flow.", null, null));
                return;
            }
            outputReader.join(1000);
            if (outputError.get() != null) {
                complete(process, new LoginStatus("FAILED",
                        "Could not read the AWS CLI sign-in result. Start sign-in again.", null, null));
                return;
            }
            if (process.exitValue() != 0) {
                complete(process, new LoginStatus("FAILED",
                        "AWS sign-in did not complete. Check the browser flow and AWS CLI configuration.",
                        null, null));
                return;
            }
            verifySignedInIdentity(process);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            process.destroy();
            complete(process, new LoginStatus("FAILED",
                    "AWS sign-in was interrupted. Start sign-in again.", null, null));
        }
    }

    private void discardOutput(Process process, AtomicReference<IOException> outputError) {
        try (InputStream output = process.getInputStream()) {
            byte[] buffer = new byte[1024];
            while (output.read(buffer) != -1) {
                // Discard CLI output so verification codes and URLs are not retained by the app.
            }
        } catch (IOException exception) {
            outputError.set(exception);
        }
    }

    private void verifySignedInIdentity(Process process) {
        try {
            GetCallerIdentityResponse identity = stsClient.getCallerIdentity();
            if (identity.account() == null || identity.arn() == null) {
                complete(process, new LoginStatus("FAILED",
                        "AWS sign-in completed, but STS returned no account identity.", null, null));
                return;
            }
            complete(process, new LoginStatus("AUTHENTICATED",
                    "AWS identity verified. Check that the account ID matches the account you intend to register.",
                    identity.account(), identity.arn()));
        } catch (SdkClientException exception) {
            complete(process, new LoginStatus("FAILED",
                    "AWS sign-in completed, but the app could not verify credentials. Check the configured SDK profile.",
                    null, null));
        } catch (StsException exception) {
            complete(process, new LoginStatus("FAILED",
                    "AWS sign-in completed, but STS could not verify the current identity.", null, null));
        }
    }

    private synchronized void complete(Process process, LoginStatus result) {
        if (activeProcess == process) {
            activeProcess = null;
            loginStatus = result;
        }
    }

    private boolean isLoopbackAddress(String address) {
        try {
            return InetAddress.getByName(address).isLoopbackAddress();
        } catch (UnknownHostException exception) {
            return false;
        }
    }

    @PreDestroy
    public synchronized void stopLoginOnShutdown() {
        if (activeProcess != null && activeProcess.isAlive()) {
            activeProcess.destroy();
        }
    }

    public static class LoginStatus {

        private final String status;
        private final String message;
        private final String accountId;
        private final String callerArn;

        private LoginStatus(String status, String message, String accountId, String callerArn) {
            this.status = status;
            this.message = message;
            this.accountId = accountId;
            this.callerArn = callerArn;
        }

        public String getStatus() {
            return status;
        }

        public String getMessage() {
            return message;
        }

        public String getAccountId() {
            return accountId;
        }

        public String getCallerArn() {
            return callerArn;
        }
    }
}
