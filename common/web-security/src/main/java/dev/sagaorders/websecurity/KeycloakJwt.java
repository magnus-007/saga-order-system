package dev.sagaorders.websecurity;

import org.springframework.boot.ssl.SslBundles;
import org.springframework.core.convert.converter.Converter;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.web.client.RestTemplate;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/** How every service validates and interprets Keycloak access tokens (spec section 10). */
public final class KeycloakJwt {

    private KeycloakJwt() {
    }

    /**
     * RS256 signature via Keycloak's JWK set, plus {@link #validator}. The keys are fetched over
     * HTTPS trusting only the named SSL bundle (a PEM CA file), so no trust-store password is
     * ever passed on a command line or printed at startup.
     */
    public static JwtDecoder decoder(JwtSecurityProperties props, SslBundles bundles) {
        NimbusJwtDecoder.JwkSetUriJwtDecoderBuilder builder = NimbusJwtDecoder.withJwkSetUri(props.jwkSetUri());
        if (props.jwkSslBundle() != null && !props.jwkSslBundle().isBlank()) {
            HttpClient client = HttpClient.newBuilder()
                    .sslContext(bundles.getBundle(props.jwkSslBundle()).createSslContext())
                    .connectTimeout(Duration.ofSeconds(5))
                    .build();
            builder.restOperations(new RestTemplate(new JdkClientHttpRequestFactory(client)));
        }
        NimbusJwtDecoder decoder = builder.build();
        decoder.setJwtValidator(validator(props));
        return decoder;
    }

    /** Issuer, expiry/not-before (default 60 s skew) and audience. */
    public static OAuth2TokenValidator<Jwt> validator(JwtSecurityProperties props) {
        OAuth2TokenValidator<Jwt> audience = new JwtClaimValidator<List<String>>("aud",
                aud -> aud != null && aud.contains(props.audience()));
        return new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer(props.issuer()), audience);
    }

    /** SCOPE_x from the scope claim plus ROLE_x from Keycloak's realm_access.roles. */
    public static Converter<Jwt, AbstractAuthenticationToken> authorities() {
        JwtGrantedAuthoritiesConverter scopes = new JwtGrantedAuthoritiesConverter();
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            Collection<GrantedAuthority> authorities = new ArrayList<>(scopes.convert(jwt));
            Object realmAccess = jwt.getClaims().get("realm_access");
            if (realmAccess instanceof Map<?, ?> map && map.get("roles") instanceof Collection<?> roles) {
                roles.forEach(r -> authorities.add(new SimpleGrantedAuthority("ROLE_" + r)));
            }
            return authorities;
        });
        return converter;
    }
}
