package edu.rutmiit.enterprise.gpuservice.service;

import edu.rutmiit.enterprise.gpuservice.api.ApiException;
import edu.rutmiit.enterprise.gpuservice.api.EstimateResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.UUID;

@Service
@Profile("!session-auth")
public class EstimateClient {
    private static final Logger log = LoggerFactory.getLogger(EstimateClient.class);
    private final RestClient billingRestClient;
    private final BillingProtection protection;
    private final OAuth2AuthorizedClientManager clients;

    public EstimateClient(RestClient billingRestClient, BillingProtection protection,
            OAuth2AuthorizedClientManager clients) {
        this.billingRestClient = billingRestClient;
        this.protection = protection;
        this.clients = clients;
    }

    public EstimateResponse estimate(UUID repairId) {
        log.info("Calling billing-service repairId={}", repairId);
        try {
            // Токен получается до входа в защитную цепочку и не расходует ее слоты и разрешения.
            var client = clients.authorize(OAuth2AuthorizeRequest.withClientRegistrationId("billing")
                    .principal("gpu-service").build());
            if (client == null) {
                throw new ApiException(HttpStatus.BAD_GATEWAY, "Не удалось получить сервисную идентичность");
            }
            return protection.execute(repairId, () -> fetch(client, repairId));
        } catch (ApiException failure) {
            throw failure;
        } catch (RestClientException | OAuth2AuthorizationException failure) {
            String result = HttpFailures.result(failure);
            log.atWarn().addKeyValue("event", "billing.unavailable")
                    .addKeyValue("outcome", result)
                    .addKeyValue("failureType", failure.getClass().getName())
                    .addKeyValue("causeType", failure.getCause() == null ? "none" : failure.getCause().getClass().getName())
                    .log("Смета недоступна");
            throw new ApiException(HttpStatus.BAD_GATEWAY,
                    "Сервис смет недоступен; причина: " + result);
        }
    }

    private EstimateResponse fetch(OAuth2AuthorizedClient client, UUID repairId) {
        var response = billingRestClient.get()
                .uri("/internal/repairs/{repairId}/estimate", repairId)
                .headers(headers -> headers.setBearerAuth(client.getAccessToken().getTokenValue()))
                .retrieve()
                .body(BillingEstimate.class);
        if (response == null) {
            throw new ApiException(HttpStatus.BAD_GATEWAY, "Пустой ответ сервиса смет");
        }
        return new EstimateResponse(response.repairId(),
                response.parts().stream()
                        .map(part -> new EstimateResponse.Part(part.name(), part.cost()))
                        .toList(),
                response.laborCost(), response.total());
    }
}
