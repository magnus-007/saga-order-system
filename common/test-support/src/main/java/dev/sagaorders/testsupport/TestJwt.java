package dev.sagaorders.testsupport;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Mints Keycloak-shaped access tokens signed with a key only the tests know. Services under
 * test verify them with the same issuer/audience/expiry validators as in production; only the
 * key source differs (a public key instead of Keycloak's JWK set).
 */
public final class TestJwt {

    public static final String ISSUER = "https://localhost:8443/realms/saga";

    private static final KeyPair TRUSTED = generate();
    private static final KeyPair UNTRUSTED = generate();

    private TestJwt() {
    }

    public static RSAPublicKey publicKey() {
        return (RSAPublicKey) TRUSTED.getPublic();
    }

    public static Builder token() {
        return new Builder();
    }

    public static String customer(String sub, String audience) {
        return token().subject(sub).audience(audience).roles("customer").scope("orders:write").sign();
    }

    public static String admin(String audience) {
        return token().subject("admin-" + UUID.randomUUID()).audience(audience).roles("admin").sign();
    }

    private static KeyPair generate() {
        try {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(2048);
            return gen.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static final class Builder {
        private String subject = "customer-" + UUID.randomUUID();
        private String issuer = ISSUER;
        private List<String> audience = List.of();
        private List<String> roles = List.of();
        private String scope = "profile";
        private Instant expiresAt = Instant.now().plusSeconds(300);
        private boolean untrustedKey;

        public Builder subject(String subject) {
            this.subject = subject;
            return this;
        }

        public Builder issuer(String issuer) {
            this.issuer = issuer;
            return this;
        }

        public Builder audience(String... audience) {
            this.audience = List.of(audience);
            return this;
        }

        public Builder roles(String... roles) {
            this.roles = List.of(roles);
            return this;
        }

        public Builder scope(String scope) {
            this.scope = scope;
            return this;
        }

        public Builder expiresAt(Instant expiresAt) {
            this.expiresAt = expiresAt;
            return this;
        }

        /** Signs with a key the service does not trust (forged token). */
        public Builder untrustedKey() {
            this.untrustedKey = true;
            return this;
        }

        public String sign() {
            try {
                JWTClaimsSet claims = new JWTClaimsSet.Builder()
                        .subject(subject)
                        .issuer(issuer)
                        .audience(audience)
                        .issueTime(Date.from(Instant.now().minusSeconds(5)))
                        .expirationTime(Date.from(expiresAt))
                        .jwtID(UUID.randomUUID().toString())
                        .claim("scope", scope)
                        .claim("realm_access", Map.of("roles", roles))
                        .build();
                SignedJWT jwt = new SignedJWT(
                        new JWSHeader.Builder(JWSAlgorithm.RS256).type(JOSEObjectType.JWT).keyID("test").build(), claims);
                jwt.sign(new RSASSASigner((untrustedKey ? UNTRUSTED : TRUSTED).getPrivate()));
                return jwt.serialize();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
