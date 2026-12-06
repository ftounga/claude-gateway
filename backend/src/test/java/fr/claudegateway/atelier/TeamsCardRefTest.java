package fr.claudegateway.atelier;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;

/** F-285 / SF-285-01 — la marque de la carte Teams : posée, lue, toujours retirée avant le modèle. */
class TeamsCardRefTest {

    private final UUID id = UUID.randomUUID();

    @Test
    void poseeLueEtRetiree() {
        String transported = TeamsCardRef.attach("Conversation Teams « A » — 1 nouveau message", id);
        assertThat(TeamsCardRef.idIn(transported)).isEqualTo(id);
        assertThat(TeamsCardRef.strip(transported)).isEqualTo("Conversation Teams « A » — 1 nouveau message");
        // Tous les chemins qui retirent la marque « suite » retirent aussi celle-ci.
        assertThat(ComplementFollowUp.withoutMark(ComplementFollowUp.CONTINUATION_MARK + transported))
                .isEqualTo("Conversation Teams « A » — 1 nouveau message");
        assertThat(ComplementFollowUp.isContinuation(transported)).isFalse();
    }

    @Test
    void uneMarqueSaisieNeVoyageJamais() {
        String typed = "bonjour " + TeamsCardRef.MARK + id + TeamsCardRef.MARK + " " + TeamsCardRef.MARK;
        assertThat(ComplementFollowUp.forTransport(typed, false)).isEqualTo("bonjour  ");
        assertThat(TeamsCardRef.idIn(ComplementFollowUp.forTransport(typed, true))).isNull();
    }

    @Test
    void sansMarque() {
        assertThat(TeamsCardRef.idIn("texte")).isNull();
        assertThat(TeamsCardRef.idIn(null)).isNull();
        assertThat(TeamsCardRef.attach("texte", null)).isEqualTo("texte");
        assertThat(TeamsCardRef.strip(null)).isNull();
        assertThat(TeamsCardRef.idIn(TeamsCardRef.MARK + "pas-un-uuid-pas-un-uuid-pas-un-uuid-x" + TeamsCardRef.MARK))
                .isNull();
    }
}
