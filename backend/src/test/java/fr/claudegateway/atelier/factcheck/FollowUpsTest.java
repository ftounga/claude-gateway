package fr.claudegateway.atelier.factcheck;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import fr.claudegateway.atelier.factcheck.FollowUps.FollowUp;
import fr.claudegateway.atelier.factcheck.FollowUps.State;
import fr.claudegateway.atelier.sends.MessageBlocks;

/** F-312 / SF-312-02 — reconnaître une relance, et la réponse qu'elle ignore. */
class FollowUpsTest {

    private static final Instant NOW = Instant.parse("2026-12-18T10:00:00Z");
    private static final Instant WINDOW = NOW.minusSeconds(3600);
    private static final String FOLLOW_UP = "Bonjour Paul, je reviens vers toi sur mon message du 14/12 : tu peux "
            + "passer tes connexions en fédération ?";
    private static final MessageFacts.Sent ORIGIN = new MessageFacts.Sent("à Paul", Instant.parse(
            "2026-12-14T09:00:00Z"), "Bonjour Paul, tu peux passer tes connexions en fédération ?", "Paul Durand", null);

    private static FollowUp check(String body, List<TeamsExcerpts.Conversation> conversations,
            List<MessageFacts.Source> sources) {
        MessageBlocks.Block block = MessageBlocks.parse("```message\nÀ : Paul Durand\n" + body + "\n```").get(0);
        return FollowUps.check(block, conversations, sources, List.of(ORIGIN), WINDOW, true);
    }

    private static List<TeamsExcerpts.Conversation> read(String title, String lines, Instant at, String terminal) {
        return TeamsExcerpts.parse("Conversation Teams « " + title + " » — 1 message\n" + lines, at, terminal);
    }

    @Test
    @DisplayName("relances explicites, à la première personne")
    void followUpWordings() {
        for (String body : List.of(FOLLOW_UP, "Je te relance sur le ticket.", "Je me permets de vous relancer.",
                "Petite relance sur les accès.", "Petit rappel : il manque la capture.",
                "Sans réponse de ta part, je garde le critère.", "Hi, any news on the test?",
                "quick reminder on the change", "Je reviens vers vous pour l’accès.")) {
            assertThat(FollowUps.isFollowUp(body)).as(body).isTrue();
        }
        for (String body : List.of("Peux-tu relancer l'éditeur ?", "Je reviens vers toi dès réception.",
                "Sans assignation d'ici vendredi, je reviens vers toi.", "Merci pour ton retour.",
                "deux relances sans réponse : on escalade", "Petite correction sur mon message de 09:17.")) {
            assertThat(FollowUps.isFollowUp(body)).as(body).isFalse();
        }
    }

    @Test
    @DisplayName("jamais lue, ou lue il y a plus d'une heure : NON_LU")
    void unread() {
        assertThat(check(FOLLOW_UP, List.of(), List.of()).state()).isEqualTo(State.NON_LU);
        assertThat(check(FOLLOW_UP, read("DURAND Paul", "— Moi, 14/12 10:00 :\nBonjour", NOW.minusSeconds(7200), null),
                List.of()).state()).isEqualTo(State.NON_LU);
        assertThat(check("Merci Paul, c'est noté.", List.of(), List.of())).isNull();
    }

    @Test
    @DisplayName("lue dans l'heure sans réponse : rien à signaler ; un groupe ne compte pas")
    void readRecently() {
        String mine = "— Moi, 14/12 10:00 :\nBonjour";
        assertThat(check(FOLLOW_UP, read("DURAND Paul", mine, NOW.minusSeconds(60), "autre"), List.of())).isNull();
        assertThat(check(FOLLOW_UP, read("DURAND Paul, MARTIN Zoé", mine, NOW, null), List.of()).state())
                .isEqualTo(State.NON_LU);
    }

    @Test
    @DisplayName("réponse arrivée après l'origine, vue dans un autre terminal : REPONDU, datée")
    void alreadyAnswered() {
        FollowUp found = check(FOLLOW_UP, read("DURAND Paul (Externe)", "— DURAND Paul (Externe), 15/12 13:10 :\n"
                + "Je ne les utilise pas.", NOW.minusSeconds(86_400), "accès"), List.of());
        assertThat(found.state()).isEqualTo(State.REPONDU);
        assertThat(found.at()).isEqualTo(Instant.parse("2026-12-15T12:10:00Z"));
        assertThat(FollowUps.describe(found)).contains("DÉJÀ RÉPONDU le 15/12 à 13:10", "« accès »",
                "Je ne les utilise pas.");
        // Écrite AVANT le message d'origine : ce n'est pas la réponse.
        assertThat(check(FOLLOW_UP, read("DURAND Paul", "— DURAND Paul, 12/12 13:10 :\nok", NOW.minusSeconds(86_400),
                "accès"), List.of()).state()).isEqualTo(State.NON_LU);
        // Lue dans l'heure par cet agent : il la connaît.
        assertThat(check(FOLLOW_UP, read("DURAND Paul", "— DURAND Paul, 15/12 13:10 :\nok", NOW, null), List.of()))
                .isNull();
    }

    @Test
    @DisplayName("mail de cette personne lu dans l'heure, ou l'utilisateur dit qu'elle n'a pas répondu : rien")
    void readElsewhere() {
        assertThat(check(FOLLOW_UP, List.of(), List.of(new MessageFacts.Source("From: Paul Durand <p@example.com>\nok",
                "lu par bash", NOW)))).isNull();
        assertThat(check(FOLLOW_UP, List.of(), List.of(new MessageFacts.Source("From: Zoé Martin", "lu par bash", NOW)))
                .state()).isEqualTo(State.NON_LU);
        assertThat(check(FOLLOW_UP, List.of(), List.of(new MessageFacts.Source("relance Paul, il n'a pas répondu",
                MessageFactGate.USER_LABEL, NOW)))).isNull();
        assertThat(check(FOLLOW_UP, List.of(), List.of(new MessageFacts.Source("relance Paul",
                MessageFactGate.USER_LABEL, NOW))).state()).isEqualTo(State.NON_LU);
    }
}
