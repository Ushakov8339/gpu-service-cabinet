package edu.rutmiit.enterprise.gpuservice.service;

import edu.rutmiit.enterprise.gpuservice.api.EstimateResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.UUID;

import static org.springframework.security.oauth2.client.web.client.RequestAttributeClientRegistrationIdResolver.clientRegistrationId;
import static org.springframework.security.oauth2.client.web.client.RequestAttributePrincipalResolver.principal;

@Service
@Profile("!session-auth")
public class EstimateClient {
    private static final Logger log = LoggerFactory.getLogger(EstimateClient.class);
    private final RestClient billingRestClient;

    public EstimateClient(RestClient billingRestClient) {
        this.billingRestClient = billingRestClient;
    }

    public EstimateResponse estimate(UUID repairId) {
        log.info("Calling billing-service repairId={}", repairId);
        return billingRestClient.get()
                .uri("/internal/repairs/{repairId}/estimate", repairId)
                .attributes(clientRegistrationId("billing"))
                .attributes(principal("gpu-service"))
                .retrieve()
                .body(EstimateResponse.class);
    }
}
