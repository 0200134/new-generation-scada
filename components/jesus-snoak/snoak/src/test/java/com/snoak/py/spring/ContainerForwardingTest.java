package com.snoak.py.spring;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.core.NestedExceptionUtils;

/** The firewall and IPS must not run on addresses that the container rewrote from client-controlled headers. */
class ContainerForwardingTest {
    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(PythonAutoConfiguration.class))
            .withPropertyValues("snoak.python.web.enabled=true");

    private static void refusesToStart(org.springframework.boot.test.context.assertj.AssertableWebApplicationContext ctx) {
        Throwable failure = ctx.getStartupFailure();
        assertNotNull(failure, "context should not start");
        Throwable root = NestedExceptionUtils.getMostSpecificCause(failure);
        assertTrue(root.getMessage().contains("trust-container-forwarding"), root.getMessage());
    }

    @Test
    void explicitForwardHeaderStrategiesAreRefused() {
        runner.withPropertyValues("server.forward-headers-strategy=native").run(ContainerForwardingTest::refusesToStart);
        runner.withPropertyValues("server.forward-headers-strategy=FRAMEWORK").run(ContainerForwardingTest::refusesToStart);
    }

    @Test
    void cloudPlatformDefaultIsRefusedToo() {
        runner.withPropertyValues("spring.main.cloud-platform=kubernetes").run(ContainerForwardingTest::refusesToStart);
    }

    @Test
    void startsWithoutForwardingOrWithAnExplicitOptIn() {
        runner.run(ctx -> assertNull(ctx.getStartupFailure()));
        runner.withPropertyValues("spring.main.cloud-platform=kubernetes", "server.forward-headers-strategy=none")
                .run(ctx -> assertNull(ctx.getStartupFailure()));
        runner.withPropertyValues("server.forward-headers-strategy=native", "snoak.python.firewall.trust-container-forwarding=true")
                .run(ctx -> assertNull(ctx.getStartupFailure()));
    }
}
