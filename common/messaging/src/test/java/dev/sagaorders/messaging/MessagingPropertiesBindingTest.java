package dev.sagaorders.messaging;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The fault-injection switches are set by Compose overlays as environment variables, so bind
 * them the way the services do: an application context whose system environment holds them.
 */
class MessagingPropertiesBindingTest {

    @EnableConfigurationProperties(MessagingProperties.class)
    static class Config {
    }

    private static ApplicationContextRunner withEnv(Map<String, Object> env) {
        return new ApplicationContextRunner()
                .withInitializer(ctx -> ctx.getEnvironment().getPropertySources().replace(
                        StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                        new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, env)))
                .withUserConfiguration(Config.class);
    }

    @Test
    void overlayEnvironmentVariablesBind() {
        withEnv(Map.of(
                "SAGA_MESSAGING_TEST_CRASH_BEFORE_ACK", "CommitStock, ReleaseStock",
                "SAGA_MESSAGING_TEST_DUPLICATE_PUBLISH", "true",
                "SAGA_MESSAGING_RELAY_ENABLED", "false")).run(ctx -> {
            MessagingProperties props = ctx.getBean(MessagingProperties.class);
            assertThat(props.test().crashBeforeAckTypes()).containsExactlyInAnyOrder("CommitStock", "ReleaseStock");
            assertThat(props.test().duplicatePublish()).isTrue();
            assertThat(props.relay().enabled()).isFalse();
        });
    }

    @Test
    void hooksAreOffByDefault() {
        withEnv(Map.of()).run(ctx -> {
            MessagingProperties props = ctx.getBean(MessagingProperties.class);
            assertThat(props.test().crashBeforeAckTypes()).isEmpty();
            assertThat(props.test().duplicatePublish()).isFalse();
            assertThat(props.relay().enabled()).isTrue();
        });
    }
}
