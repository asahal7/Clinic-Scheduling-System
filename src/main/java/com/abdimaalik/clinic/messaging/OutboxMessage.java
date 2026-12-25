package com.abdimaalik.clinic.messaging;

import java.util.UUID;

public record OutboxMessage(UUID id, String eventType, String payload) {
}
