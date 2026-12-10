package io.paymesh.notification;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;

@Configuration
class KafkaConfig {

    /** Retries after 1, 2, 4, 8 and 16 seconds, then parks the record on the dead-letter topic. */
    @Bean
    DefaultErrorHandler errorHandler(KafkaOperations<Object, Object> kafka) {
        ExponentialBackOffWithMaxRetries backOff = new ExponentialBackOffWithMaxRetries(5);
        backOff.setInitialInterval(1_000);
        backOff.setMultiplier(2);
        DefaultErrorHandler handler = new DefaultErrorHandler(
                new DeadLetterPublishingRecoverer(kafka,
                        (record, error) -> new TopicPartition(record.topic() + ".DLT", record.partition())),
                backOff);
        handler.addNotRetryableExceptions(InvalidEventException.class);
        return handler;
    }

    @Bean
    NewTopic paymentsTopic() {
        return TopicBuilder.name("paymesh.payments.v1").partitions(6).replicas(1).build();
    }

    @Bean
    NewTopic paymentsDeadLetters() {
        return TopicBuilder.name("paymesh.payments.v1.DLT").partitions(6).replicas(1).build();
    }
}
