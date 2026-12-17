package fr.claudegateway.atelier;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

/** F-277 / SF-277-05 : un changement de modèle se lit dans la réponse. */
class ServedModelNoteTest {

    @Test
    void silentWhenTheRequestedModelServed() {
        assertThat(ServedModelNote.of("claude-opus-5-5", List.of("claude-opus-5-5"))).isEmpty();
        assertThat(ServedModelNote.of("claude-haiku-4-5", List.of("claude-haiku-4-5-20251001"))).isEmpty();
        assertThat(ServedModelNote.of("claude-opus-5-5", List.of())).isEmpty();
        assertThat(ServedModelNote.of(null, List.of("claude-opus-5"))).isEmpty();
    }

    @Test
    void namesTheStandIn() {
        assertThat(ServedModelNote.of("claude-opus-5-5", List.of("claude-opus-5-5", "claude-opus-5")))
                .contains("Opus 5.5 n'a pas pu").contains("par Opus 5.");
        // Opus 5 demandé, Opus 5.5 servi : deux modèles distincts malgré le préfixe commun.
        assertThat(ServedModelNote.of("claude-opus-5", List.of("claude-opus-5-5"))).contains("par Opus 5.5.");
    }
}
