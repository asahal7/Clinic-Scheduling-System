package com.abdimaalik.clinic;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import com.abdimaalik.clinic.messaging.OutboxRelay;
import com.abdimaalik.clinic.messaging.OutboxRelayScheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

/** Other tests switch the timer off, so this one checks it runs with the real application.properties. */
class OutboxRelaySchedulerTest {

    @Test
    void timerKeepsCallingTheRelay() {
        OutboxRelay relay = mock(OutboxRelay.class);

        new ApplicationContextRunner()
                .withInitializer(new ConfigDataApplicationContextInitializer())
                .withPropertyValues("clinic.outbox.relay.enabled=true")
                .withBean(OutboxRelay.class, () -> relay)
                .withUserConfiguration(OutboxRelayScheduler.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    verify(relay, timeout(Duration.ofSeconds(5).toMillis()).atLeast(2)).publishUnsent();
                });
    }
}
