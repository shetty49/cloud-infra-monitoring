package com.cloudmonitoring.account;

import java.io.IOException;
import java.util.List;

@FunctionalInterface
public interface AwsLoginProcessLauncher {

    Process start(List<String> command) throws IOException;
}
