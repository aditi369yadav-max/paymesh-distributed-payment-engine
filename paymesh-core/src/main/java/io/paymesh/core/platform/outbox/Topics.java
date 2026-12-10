package io.paymesh.core.platform.outbox;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
class Topics {

    @Bean
    NewTopic paymentsTopic() {
        return TopicBuilder.name("paymesh.payments.v1").partitions(6).replicas(1).build();
    }

    @Bean
    NewTopic ledgerTopic() {
        return TopicBuilder.name("paymesh.ledger.v1").partitions(6).replicas(1).build();
    }
}
