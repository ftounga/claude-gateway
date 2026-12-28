package fr.claudegateway.reunion;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;

/** F-306 / SF-306-02 — l'effort n'est jamais vide : Bedrock refuserait l'appel (SF-277-03). */
class ReunionPropertiesTest {

    @Test
    void blankOrUnknownSettingsFallBackToTheDefaults() {
        for (String effort : new String[] {null, "", "  ", "turbo"}) {
            ReunionProperties properties = new ReunionProperties(" ", effort, Duration.ZERO);
            assertThat(properties.effort()).isEqualTo("low");
            assertThat(properties.model()).isEqualTo("claude-sonnet-5-5");
            assertThat(properties.timeout()).isEqualTo(Duration.ofSeconds(20));
        }
        assertThat(new ReunionProperties("claude-haiku-5-5", " Medium ", null).effort()).isEqualTo("medium");
    }
}
