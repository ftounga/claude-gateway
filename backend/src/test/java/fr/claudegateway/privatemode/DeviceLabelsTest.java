package fr.claudegateway.privatemode;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** F-289 / SF-289-01 — libellés d'appareil et badges, sans contexte Spring. */
class DeviceLabelsTest {

    @ParameterizedTest(name = "{1}")
    @CsvSource(delimiter = '|', value = {
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36|Chrome · Windows",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/131.0 Safari/537.36 Edg/131.0|Edge · Windows",
            "Mozilla/5.0 (X11; Linux x86_64; rv:133.0) Gecko/20100101 Firefox/133.0|Firefox · Linux",
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_5) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Safari/605.1.15|Safari · macOS",
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36|Chrome · Android",
            "Mozilla/5.0 (Linux; Android 14; Pixel 8; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/131.0 Mobile Safari/537.36|Compagnon · Android",
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) AppleWebKit/605.1.15 Version/17.5 Mobile/15E148 Safari/604.1|Safari · iOS",
            "curl/8.5.0|Navigateur"
    })
    void labelFromUserAgent(String userAgent, String expected) {
        assertThat(DeviceLabels.fromUserAgent(userAgent)).isEqualTo(expected);
    }

    @Test
    @DisplayName("Sans User-Agent : « Navigateur » ; stocké tronqué à 400")
    void missingOrLongUserAgent() {
        assertThat(DeviceLabels.fromUserAgent(null)).isEqualTo("Navigateur");
        assertThat(DeviceLabels.stored("x".repeat(500))).hasSize(400);
        assertThat(DeviceLabels.stored(null)).isEmpty();
    }

    @Test
    @DisplayName("Un libellé est rogné ; vide ou plus de 60 caractères : refusé")
    void normalizeLabel() {
        assertThat(DeviceLabels.normalize("  PC maison  ")).isEqualTo("PC maison");
        assertThat(DeviceLabels.normalize("   ")).isNull();
        assertThat(DeviceLabels.normalize("x".repeat(61))).isNull();
        assertThat(DeviceLabels.normalize(null)).isNull();
    }

    @Test
    @DisplayName("Un badge : 32 octets aléatoires en base64url (43 caractères), jamais deux fois le même ; empreinte hexadécimale")
    void badges() {
        String a = DeviceBadges.newBadge();
        String b = DeviceBadges.newBadge();
        assertThat(a).hasSize(43).matches("[A-Za-z0-9_-]+").isNotEqualTo(b);
        assertThat(DeviceBadges.sha256(a)).hasSize(64).matches("[0-9a-f]+").isNotEqualTo(a);
    }
}
