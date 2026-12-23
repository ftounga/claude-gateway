package fr.claudegateway.runner.process;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** F-308 / SF-308-03 — fraîcheur de process_status : l'âge d'une tâche terminée est le temps écoulé depuis sa fin. */
class ProcessDigestFreshnessTest {

    private static final OffsetDateTime NOW = OffsetDateTime.of(2026, 12, 23, 14, 0, 0, 0, ZoneOffset.UTC);
    private static final UUID WS = UUID.randomUUID();

    private static BackgroundProcessView done(OffsetDateTime startedAt, OffsetDateTime endedAt) {
        return new BackgroundProcessView(UUID.randomUUID(), UUID.randomUUID(), "EDENRED", WS, "Audit",
                "Relevé WAF AWS", "FILE", "DONE", null, null, null, null, null, 0, List.of(),
                startedAt, endedAt, endedAt);
    }

    private static BackgroundProcessView running(OffsetDateTime startedAt) {
        return new BackgroundProcessView(UUID.randomUUID(), UUID.randomUUID(), "EDENRED", WS, "Audit",
                "Audit AWS", "FILE", "RUNNING", null, null, null, null, null, null, List.of(),
                startedAt, startedAt, null);
    }

    @Test
    @DisplayName("tâche finie hier : « il y a 17 h » + « a tourné 3 min », jamais « depuis 3 min »")
    void tacheDeLaVeille() {
        OffsetDateTime endedAt = NOW.minusHours(17);
        BackgroundProcessView p = done(endedAt.minusMinutes(3), endedAt);

        String text = ProcessDigest.describe(List.of(p), NOW, WS);

        assertThat(text).contains("fini").contains("il y a 17 h").contains("(a tourné 3 min)");
        assertThat(text).doesNotContain("depuis 3 min");
    }

    @Test
    @DisplayName("recalcul : lue plus tard, « il y a » augmente")
    void recalculeDepuisMaintenant() {
        OffsetDateTime endedAt = NOW.minusHours(17);
        BackgroundProcessView p = done(endedAt.minusMinutes(3), endedAt);

        assertThat(ProcessDigest.describe(List.of(p), NOW, WS)).contains("il y a 17 h");
        assertThat(ProcessDigest.describe(List.of(p), NOW.plusHours(1), WS)).contains("il y a 18 h");
    }

    @Test
    @DisplayName("finie il y a moins d'une minute : « à l'instant »")
    void finieAlInstant() {
        OffsetDateTime endedAt = NOW.minusSeconds(20);
        String text = ProcessDigest.describe(List.of(done(endedAt.minusMinutes(5), endedAt)), NOW, WS);
        assertThat(text).contains("à l'instant").contains("(a tourné 5 min)");
    }

    @Test
    @DisplayName("now antérieur à la fin (horloge) : « à l'instant », jamais de durée négative")
    void jamaisNegatif() {
        OffsetDateTime endedAt = NOW.plusMinutes(2);
        String text = ProcessDigest.describe(List.of(done(NOW.minusMinutes(1), endedAt)), NOW, WS);
        assertThat(text).contains("à l'instant").doesNotContain("il y a -").doesNotContain("il y a 0");
    }

    @Test
    @DisplayName("tâche en cours : « depuis <écoulé depuis le début> », inchangé")
    void enCoursInchange() {
        String text = ProcessDigest.describe(List.of(running(NOW.minusMinutes(12))), NOW, WS);
        assertThat(text).contains("en cours").contains("depuis 12 min");
    }
}
