package dev.sagaorders.testsupport;

import org.springframework.test.context.DynamicPropertyRegistry;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import java.io.InputStream;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.CertificateFactory;
import java.time.Duration;

/**
 * A throwaway self-signed certificate so services under test serve HTTPS exactly as in the
 * stack (TLS is never switched off, not even in tests). Generated once per JVM with OpenSSL,
 * which gen-dev-certs.sh already requires.
 */
public final class TestTls {

    private static Path certFile;
    private static Path keyFile;
    private static HttpClient client;

    private TestTls() {
    }

    private static synchronized void ensure() {
        if (certFile != null) {
            return;
        }
        try {
            Path dir = Files.createTempDirectory("saga-test-tls");
            Path cert = dir.resolve("server.crt");
            Path key = dir.resolve("server.key");
            Process p = new ProcessBuilder("openssl", "req", "-x509", "-newkey", "ec",
                    "-pkeyopt", "ec_paramgen_curve:P-256", "-nodes", "-days", "1",
                    "-subj", "/CN=localhost",
                    "-addext", "subjectAltName=DNS:localhost,IP:127.0.0.1",
                    "-keyout", key.toString(), "-out", cert.toString())
                    .redirectErrorStream(true).start();
            String output = new String(p.getInputStream().readAllBytes());
            if (p.waitFor() != 0) {
                throw new IllegalStateException("openssl failed: " + output);
            }
            certFile = cert;
            keyFile = key;
        } catch (Exception e) {
            throw new IllegalStateException("Could not create test TLS certificate", e);
        }
    }

    /** Points the service's "edge" SSL bundle at the test certificate. */
    public static void register(DynamicPropertyRegistry registry) {
        ensure();
        registry.add("spring.ssl.bundle.pem.edge.keystore.certificate", () -> "file:" + certFile);
        registry.add("spring.ssl.bundle.pem.edge.keystore.private-key", () -> "file:" + keyFile);
        // The "internal" trust bundle (dev CA in the stack) must load; tests trust their own cert.
        registry.add("spring.ssl.bundle.pem.internal.truststore.certificate", () -> "file:" + certFile);
    }

    /** An HTTP client that trusts only the test certificate. */
    public static synchronized HttpClient httpClient() {
        ensure();
        if (client == null) {
            try (InputStream in = Files.newInputStream(certFile)) {
                KeyStore trust = KeyStore.getInstance("PKCS12");
                trust.load(null, null);
                trust.setCertificateEntry("test", CertificateFactory.getInstance("X.509").generateCertificate(in));
                TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
                tmf.init(trust);
                SSLContext ctx = SSLContext.getInstance("TLS");
                ctx.init(null, tmf.getTrustManagers(), null);
                client = HttpClient.newBuilder().sslContext(ctx).connectTimeout(Duration.ofSeconds(5)).build();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
        return client;
    }
}
