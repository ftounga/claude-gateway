package fr.claudegateway.atelier;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;

/** Seuils du contexte (F-310 / SF-310-02) : défauts d'avant, réglage par variables d'environnement. */
class AtelierContextPropertiesTest {

    @Test
    void theDefaultsAreThePreviousValues() {
        assertThat(new AtelierContextProperties(null, null, null, null))
                .isEqualTo(new AtelierContextProperties(200_000, 3, 20_000, 0));
    }

    @Test
    void aZeroOrNegativeValueNeverDisablesTheSafetyNet() {
        assertThat(new AtelierContextProperties(0, 0, -1, -5))
                .isEqualTo(new AtelierContextProperties(200_000, 3, 20_000, 0));
    }

    @Test
    void theShippedConfigurationKeepsThePreviousValues() throws Exception {
        assertThat(bound(Map.of())).isEqualTo(new AtelierContextProperties(200_000, 3, 20_000, 0));
    }

    @Test
    void theFourEnvironmentVariablesDriveTheThresholds() throws Exception {
        assertThat(bound(Map.of("APP_ATELIER_CONTEXT_CLEAR_TRIGGER_TOKENS", "700000",
                "APP_ATELIER_CONTEXT_CLEAR_KEEP", "20", "APP_ATELIER_CONTEXT_CLEAR_AT_LEAST", "100000",
                "APP_ATELIER_CONTEXT_SUMMARY_TRIGGER_TOKENS", "600000")))
                .isEqualTo(new AtelierContextProperties(700_000, 20, 100_000, 600_000));
    }

    private static AtelierContextProperties bound(Map<String, Object> variables) throws Exception {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("variables", variables));
        new YamlPropertySourceLoader().load("application", new ClassPathResource("application.yml"))
                .forEach(environment.getPropertySources()::addLast);
        ConfigurationPropertySources.attach(environment);
        return Binder.get(environment).bind("app.atelier.context", AtelierContextProperties.class).get();
    }
}
