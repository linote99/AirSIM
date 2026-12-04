package com.airsim.remote;

/** Manual emulator/device smoke-test host: prints its pairing port and stays alive. */
public final class FakeHostMain {
    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 0;
        try (RemoteIntegrationTests.FakeHost host =
                     new RemoteIntegrationTests.FakeHost("0.0.0.0", port, "123456", null)) {
            System.out.println("FAKE_AIRSIM_HOST pairing_port=" + host.port()
                    + " code=123456 agent=agent-test-1");
            System.out.flush();
            Thread.sleep(Long.MAX_VALUE);
        }
    }
}
