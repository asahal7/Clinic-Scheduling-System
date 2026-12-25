package com.abdimaalik.clinic;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.RabbitMQContainer;

/** RabbitMQ and Mailpit, kept separate so only messaging tests pay for the extra memory. */
@TestConfiguration(proxyBeanMethods = false)
public class MessagingContainersConfiguration {

    static final int MAILPIT_API_PORT = 8025;

    @Bean
    @ServiceConnection
    RabbitMQContainer rabbit() {
        return new RabbitMQContainer("rabbitmq:4-alpine");
    }

    @Bean
    GenericContainer<?> mailpit(DynamicPropertyRegistry properties) {
        GenericContainer<?> mailpit = new GenericContainer<>("axllent/mailpit:v1.35.1")
                .withExposedPorts(1025, MAILPIT_API_PORT);
        properties.add("spring.mail.host", mailpit::getHost);
        properties.add("spring.mail.port", () -> mailpit.getMappedPort(1025));
        return mailpit;
    }
}
