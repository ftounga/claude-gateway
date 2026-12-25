package fr.claudegateway.atelier.factcheck;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** F-312 / SF-312-01 — les conversations Teams retrouvées dans un message, et les personnes qu'elles nomment. */
class TeamsExcerptsTest {

    private static final Instant READ = Instant.parse("2027-01-04T09:00:00Z");
    private static final String BLOCK = "Regarde :\nConversation Teams « DURAND Paul (Externe) » — 3 nouveaux messages\n"
            + "— Moi, 30/12 10:00 :\nBonjour Paul,\n- un point\n— DURAND Paul (Externe), 04/01 09:30 :\nC'est fait.\n"
            + "— DURAND Paul (Externe) :\na réagi\n\nConversation Teams « Projet X | Général » — 1 message\n— Zoé, 04/01 08:00 :\nok";

    @Test
    @DisplayName("chaque conversation, ses messages, « Moi », l'année déduite de la lecture")
    void parse() {
        List<TeamsExcerpts.Conversation> found = TeamsExcerpts.parse(BLOCK, READ, "autre");
        assertThat(found).extracting(TeamsExcerpts.Conversation::title)
                .containsExactly("DURAND Paul (Externe)", "Projet X | Général");
        List<TeamsExcerpts.Line> lines = found.get(0).lines();
        assertThat(lines).hasSize(3);
        assertThat(lines.get(0).mine()).isTrue();
        assertThat(lines.get(0).at()).isEqualTo(Instant.parse("2026-12-30T09:00:00Z"));
        assertThat(lines.get(0).text()).isEqualTo("Bonjour Paul,\n- un point");
        assertThat(lines.get(1).at()).isEqualTo(Instant.parse("2027-01-04T08:30:00Z"));
        assertThat(lines.get(2).at()).isNull();
    }

    @Test
    @DisplayName("texte sans bloc, date impossible : rien, jamais d'erreur")
    void tolerant() {
        assertThat(TeamsExcerpts.parse(null, READ, null)).isEmpty();
        assertThat(TeamsExcerpts.parse("bonjour", READ, null)).isEmpty();
        assertThat(TeamsExcerpts.parse("Conversation Teams « A B » — 1 message\n— A B, 31/02 10:00 :\nx", READ, null)
                .get(0).lines().get(0).at()).isNull();
    }

    @Test
    @DisplayName("personnes : ordre et casse libres, groupe ≠ conversation directe")
    void people() {
        assertThat(TeamsExcerpts.isDirectWith("DURAND Paul (Externe)", "Paul Durand")).isTrue();
        assertThat(TeamsExcerpts.isDirectWith("DURAND Paul", "Paul")).isTrue();
        assertThat(TeamsExcerpts.isDirectWith("DURAND Paul, MARTIN Zoé", "Paul Durand")).isFalse();
        assertThat(TeamsExcerpts.isDirectWith("DURAND Paul, MARTIN Zoé", "Zoé Martin, Paul Durand")).isTrue();
        assertThat(TeamsExcerpts.isDirectWith("DURAND Paul", "Paul Martin")).isFalse();
        assertThat(TeamsExcerpts.isDirectWith("DURAND Paul", null)).isFalse();
        assertThat(TeamsExcerpts.namedPeople("DURAND Paul (Externe), MARTIN Zoé")).isNotNull();
        assertThat(TeamsExcerpts.namedPeople("Projet X | Général")).isNull();
        assertThat(TeamsExcerpts.namedPeople("Lot 4")).isNull();
    }
}
