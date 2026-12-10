package com.cloudmonitoring.account;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.sts.StsClient;
import software.amazon.awssdk.services.sts.model.GetCallerIdentityResponse;

class AwsCliLoginServiceTest {

    @Test
    void startsBrowserLoginAndReturnsTheVerifiedCallerIdentity() throws Exception {
        ControlledProcess process = new ControlledProcess();
        AtomicReference<List<String>> command = new AtomicReference<>();
        AwsLoginProcessLauncher launcher = value -> {
            command.set(value);
            return process;
        };
        StsClient stsClient = mock(StsClient.class);
        when(stsClient.getCallerIdentity()).thenReturn(GetCallerIdentityResponse.builder()
                .account("111122223333")
                .arn("arn:aws:sts::111122223333:assumed-role/AccountFullAccessRole/session")
                .build());
        AwsCliLoginService service = new AwsCliLoginService(
                stsClient, launcher, "cloud-monitoring-java-login", "us-east-1", "127.0.0.1");

        assertEquals("AUTHENTICATING", service.startLogin().getStatus());
        assertEquals(Arrays.asList("aws", "login", "--profile", "cloud-monitoring-java-login",
                "--region", "us-east-1"), command.get());

        process.complete(0);
        AwsCliLoginService.LoginStatus result = awaitTerminalStatus(service);

        assertEquals("AUTHENTICATED", result.getStatus());
        assertEquals("111122223333", result.getAccountId());
        assertEquals("arn:aws:sts::111122223333:assumed-role/AccountFullAccessRole/session",
                result.getCallerArn());
        service.stopLoginOnShutdown();
    }

    @Test
    void refusesToStartBrowserLoginWhenTheApplicationIsNotBoundToLoopback() {
        AwsLoginProcessLauncher launcher = command -> {
            throw new AssertionError("The AWS CLI must not start for a network-bound application");
        };
        AwsCliLoginService service = new AwsCliLoginService(
                mock(StsClient.class), launcher, "cloud-monitoring-java-login", "us-east-1", "0.0.0.0");

        assertThrows(AwsConnectionCheckException.class, service::startLogin);
    }

    private AwsCliLoginService.LoginStatus awaitTerminalStatus(AwsCliLoginService service)
            throws InterruptedException {
        for (int attempt = 0; attempt < 100; attempt++) {
            AwsCliLoginService.LoginStatus status = service.getStatus();
            if (!"AUTHENTICATING".equals(status.getStatus())) {
                return status;
            }
            Thread.sleep(10);
        }
        return service.getStatus();
    }

    private static class ControlledProcess extends Process {

        private final CountDownLatch completed = new CountDownLatch(1);
        private volatile int exitCode;

        @Override
        public OutputStream getOutputStream() {
            return new ByteArrayOutputStream();
        }

        @Override
        public InputStream getInputStream() {
            return new ByteArrayInputStream(new byte[0]);
        }

        @Override
        public InputStream getErrorStream() {
            return new ByteArrayInputStream(new byte[0]);
        }

        @Override
        public int waitFor() throws InterruptedException {
            completed.await();
            return exitCode;
        }

        @Override
        public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
            return completed.await(timeout, unit);
        }

        @Override
        public int exitValue() {
            if (completed.getCount() > 0) {
                throw new IllegalThreadStateException("Process is still running");
            }
            return exitCode;
        }

        @Override
        public void destroy() {
            complete(1);
        }

        @Override
        public boolean isAlive() {
            return completed.getCount() > 0;
        }

        private void complete(int code) {
            exitCode = code;
            completed.countDown();
        }
    }
}
