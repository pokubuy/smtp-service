package org.pokubuy.notifications;

import org.apache.kafka.common.TopicPartition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@Configuration(proxyBeanMethods = false)
@Profile("!mock")
class KafkaIntake {
    private final ObjectMapper json;
    private final EventIntake intake;

    KafkaIntake(ObjectMapper json, EventIntake intake) {
        this.json = json;
        this.intake = intake;
    }

    @KafkaListener(topics = "${notifications.kafka-topic}")
    public void receive(String payload) {
        try {
            intake.accept(json.readValue(payload, NotificationEvent.class));
        } catch (JacksonException | IllegalArgumentException invalidEvent) {
            throw new InvalidEventException();
        }
    }

    @Bean
    CommonErrorHandler notificationErrorHandler(KafkaTemplate<Object, Object> kafka,
                                                @Value("${notifications.kafka-topic}") String topic) {
        var recoverer = new DeadLetterPublishingRecoverer(kafka,
                (record, failure) -> new TopicPartition(topic + ".DLT", -1));
        recoverer.setFailIfSendResultIsError(true);
        var handler = new DefaultErrorHandler(recoverer, new FixedBackOff(1000, FixedBackOff.UNLIMITED_ATTEMPTS));
        handler.addNotRetryableExceptions(InvalidEventException.class);
        return handler;
    }

    private static final class InvalidEventException extends RuntimeException {
        InvalidEventException() {
            super("Invalid notification event");
        }
    }
}
