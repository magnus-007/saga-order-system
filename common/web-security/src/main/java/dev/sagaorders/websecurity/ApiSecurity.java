package dev.sagaorders.websecurity;

import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.web.BearerTokenAuthenticationEntryPoint;
import org.springframework.security.oauth2.server.resource.web.access.BearerTokenAccessDeniedHandler;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;

/**
 * The parts of a service's filter chain that must be identical everywhere: bearer-token
 * resource server, stateless sessions, and problem+json 401/403 responses that keep the
 * standard WWW-Authenticate header. Each service adds its own authorization rules.
 */
public final class ApiSecurity {

    private ApiSecurity() {
    }

    public static HttpSecurity apply(HttpSecurity http) throws Exception {
        AuthenticationEntryPoint unauthorized = unauthorized();
        AccessDeniedHandler forbidden = forbidden();
        return http
                .oauth2ResourceServer(o -> o
                        .jwt(j -> j.jwtAuthenticationConverter(KeycloakJwt.authorities()))
                        .authenticationEntryPoint(unauthorized)
                        .accessDeniedHandler(forbidden))
                .exceptionHandling(e -> e.authenticationEntryPoint(unauthorized).accessDeniedHandler(forbidden))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                // Stateless bearer-token API: no cookies, so no CSRF exposure.
                .csrf(c -> c.disable())
                .requestCache(c -> c.disable());
    }

    private static AuthenticationEntryPoint unauthorized() {
        BearerTokenAuthenticationEntryPoint bearer = new BearerTokenAuthenticationEntryPoint();
        return (req, res, ex) -> {
            bearer.commence(req, res, ex); // sets status and WWW-Authenticate
            ProblemJson.write(res, 401, "Unauthorized", "A valid bearer token is required");
        };
    }

    private static AccessDeniedHandler forbidden() {
        BearerTokenAccessDeniedHandler bearer = new BearerTokenAccessDeniedHandler();
        return (req, res, ex) -> {
            bearer.handle(req, res, ex);
            ProblemJson.write(res, 403, "Forbidden", "The token lacks the required scope or role");
        };
    }
}
