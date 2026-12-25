package com.abdimaalik.clinic.messaging;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** Separate from the relay so tests can switch the timer off and call the relay themselves. */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "clinic.outbox.relay.enabled", matchIfMissing = true)
public class OutboxRelayScheduler {

    private final OutboxRelay relay;

    public OutboxRelayScheduler(OutboxRelay relay) {
        this.relay = relay;
    }

    @Scheduled(fixedDelayString = "${clinic.outbox.relay.delay-ms}")
    void publishUnsent() {
        relay.publishUnsent();
    }
}
