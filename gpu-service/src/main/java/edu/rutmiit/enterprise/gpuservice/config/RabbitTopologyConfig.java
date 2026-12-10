package edu.rutmiit.enterprise.gpuservice.config;

import edu.rutmiit.enterprise.events.MessagingTopology;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RabbitTopologyConfig {
    @Bean
    TopicExchange domainExchange() {
        return new TopicExchange(MessagingTopology.DOMAIN_EXCHANGE, true, false);
    }
}
