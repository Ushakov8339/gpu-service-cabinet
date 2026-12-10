package edu.rutmiit.enterprise.audit.config;

import edu.rutmiit.enterprise.events.MessagingTopology;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RabbitConfig {
    private static final String DLX = "gpu.dead-letter.v1";

    @Bean
    TopicExchange domainExchange() {
        return new TopicExchange(MessagingTopology.DOMAIN_EXCHANGE, true, false);
    }

    @Bean
    DirectExchange deadLetterExchange() {
        return new DirectExchange(DLX, true, false);
    }

    @Bean
    Queue auditQueue() {
        return QueueBuilder.durable(MessagingTopology.AUDIT_QUEUE)
                .deadLetterExchange(DLX)
                .deadLetterRoutingKey(MessagingTopology.AUDIT_DLQ)
                .build();
    }

    @Bean
    Queue auditDeadLetterQueue() {
        return QueueBuilder.durable(MessagingTopology.AUDIT_DLQ).build();
    }

    @Bean
    Binding auditBinding(Queue auditQueue, TopicExchange domainExchange) {
        return BindingBuilder.bind(auditQueue).to(domainExchange)
                .with(MessagingTopology.AUDIT_ROUTING_PATTERN);
    }

    @Bean
    Binding dlqBinding(Queue auditDeadLetterQueue, DirectExchange deadLetterExchange) {
        return BindingBuilder.bind(auditDeadLetterQueue).to(deadLetterExchange)
                .with(MessagingTopology.AUDIT_DLQ);
    }
}
