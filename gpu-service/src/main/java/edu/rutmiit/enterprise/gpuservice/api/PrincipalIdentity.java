package edu.rutmiit.enterprise.gpuservice.api;

import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.security.Principal;

/**
 * Keycloak в этом realm выдаёт access token без claim sub, поэтому имя принципала
 * берется из preferred_username, а не из JwtAuthenticationToken.getName().
 */
public final class PrincipalIdentity {
    private PrincipalIdentity() {
    }

    public static String of(Principal principal) {
        if (principal == null) {
            return null;
        }
        String name = principal.getName();
        if (name != null && !name.isBlank()) {
            return name;
        }
        if (principal instanceof JwtAuthenticationToken token) {
            Jwt jwt = token.getToken();
            String preferred = jwt.getClaimAsString("preferred_username");
            if (preferred != null && !preferred.isBlank()) {
                return preferred;
            }
            return jwt.getClaimAsString("azp");
        }
        return name;
    }
}
