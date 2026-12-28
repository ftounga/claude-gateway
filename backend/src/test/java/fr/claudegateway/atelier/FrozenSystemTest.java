package fr.claudegateway.atelier;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import fr.claudegateway.agent.AgentContentBlock;
import fr.claudegateway.agent.AgentMessage;
import fr.claudegateway.atelier.FrozenSystem.Action;
import fr.claudegateway.atelier.FrozenSystem.Decision;
import fr.claudegateway.atelier.FrozenSystem.Frozen;
import fr.claudegateway.atelier.FrozenSystem.Text;

/** La consigne figée d'une conversation et l'annonce de ce qui a changé (F-305 / SF-305-02). */
class FrozenSystemTest {

    private static final String DIRECTIVES = "Rôle.\nDoctrine A.\n";
    private static final String DAY_1 = DIRECTIVES + "--- Environnement ---\nDate du jour : 2026-12-17\n\n"
            + "--- Conventions du projet (CLAUDE.md) ---\n# Git\nRègle 1.\n# Tests\nRègle 2.\n"
            + "--- Fin des conventions du projet (CLAUDE.md) ---\n";
    private static final String DAY_2 = DAY_1.replace("2026-12-17", "2026-12-18");
    private static final OffsetDateTime BOUNDARY = OffsetDateTime.of(2026, 12, 1, 8, 0, 0, 123_456_789, ZoneOffset.UTC);

    private static Text text(String value) {
        return new Text(value, 7, DIRECTIVES.length());
    }

    private static Decision decide(String fresh, String frozen) {
        return FrozenSystem.decide(text(fresh), new Frozen(text(frozen), BOUNDARY), BOUNDARY);
    }

    /** Un message de l'utilisateur, l'annonce due jointe en tête, comme la boucle le fait. */
    private static List<AgentMessage> say(List<AgentMessage> messages, Decision decision, String words) {
        String note = decision.noteFor(messages);
        messages.add(AgentMessage.userText(note == null ? words : note + "\n" + words));
        messages.add(AgentMessage.assistant(List.of(new AgentContentBlock.Text("Fait."))));
        return messages;
    }

    @Test
    void theFirstTurnFreezesTheSystemItSends() {
        Decision decision = FrozenSystem.decide(text(DAY_1), null, null);
        assertThat(decision.action()).isEqualTo(Action.FROZEN_NEW);
        assertThat(decision.freezeNow()).isTrue();
        assertThat(decision.sent().value()).isEqualTo(DAY_1);
        assertThat(decision.noteFor(List.of())).isNull();
    }

    @Test
    void anUnchangedSystemIsSentFrozenWithoutNote() {
        Decision decision = FrozenSystem.decide(text(DAY_1), new Frozen(text(DAY_1), BOUNDARY),
                BOUNDARY.withNano(123_457_000));
        assertThat(decision.action()).isEqualTo(Action.KEPT);
        assertThat(decision.noteFor(List.of())).isNull();
    }

    @Test
    void aNewDayKeepsTheFrozenSystemAndAnnouncesOnlyTheDate() {
        Decision decision = decide(DAY_2, DAY_1);
        assertThat(decision.action()).isEqualTo(Action.KEPT);
        assertThat(decision.freezeNow()).isFalse();
        assertThat(decision.sent()).isEqualTo(text(DAY_1));
        assertThat(decision.noteFor(List.of())).isEqualTo(FrozenSystem.NOTE_HEADER + "Dans « Environnement » :\n"
                + "- Date du jour : 2026-12-17\n+ Date du jour : 2026-12-18\n" + FrozenSystem.NOTE_FOOTER);
    }

    @Test
    void anAnnouncementStillInTheMessagesIsNotRepeatedAndIsRedoneOnceGone() {
        Decision decision = decide(DAY_2, DAY_1);
        List<AgentMessage> messages = say(new ArrayList<>(), decision, "bonjour");
        assertThat(decision.noteFor(messages)).isNull();
        // Le message qui la portait est résumé, sorti de la fenêtre, ou rejoué sans son annonce.
        assertThat(decision.noteFor(List.of(AgentMessage.userText("bonjour")))).contains("+ Date du jour : 2026-12-18");
    }

    @Test
    void aRemovedRuleIsNamedAsNoLongerInForce() {
        String note = decide(DAY_1.replace("Règle 1.\n", ""), DAY_1).noteFor(List.of());
        assertThat(note).contains("« - » : ligne retirée, elle n'est PLUS en vigueur, ne l'applique plus.")
                .contains("Dans « Conventions du projet (CLAUDE.md) › # Git » :\n- Règle 1.\n")
                .doesNotContain("\n+ ");
    }

    @Test
    void aLineStillInForceElsewhereIsNeverCalledRemoved() {
        String twice = DAY_1.replace("Règle 2.", "Règle 2.\nRègle 1.");
        String note = decide(twice.replace("# Git\nRègle 1.\n", "# Git\n"), twice).noteFor(List.of());
        assertThat(note).contains("\n~ Règle 1.\n").doesNotContain("\n- Règle 1.");
    }

    @Test
    void successiveChangesAreCumulativeAndCancelWhatNoLongerHolds() {
        String b = DAY_2.replace("Règle 1.", "Règle 1 bis.");
        String c = DAY_2.replace("Règle 1.", "Règle 1 ter.");
        List<AgentMessage> messages = say(new ArrayList<>(), decide(b, DAY_1), "un");
        String note = decide(c, DAY_1).noteFor(messages);

        assertThat(note).startsWith(FrozenSystem.NOTE_HEADER)
                .contains("- Date du jour : 2026-12-17\n+ Date du jour : 2026-12-18\n")
                .contains("- Règle 1.\n+ Règle 1 ter.\n")
                // L'annonce d'avant disait « + Règle 1 bis. » : elle est annulée nommément.
                .contains("« - » n'est PLUS en vigueur").contains("\n- Règle 1 bis.\n");
        assertThat(decide(c, DAY_1).noteFor(say(messages, decide(c, DAY_1), "deux"))).isNull();
    }

    @Test
    void aRuleRemovedThenRestoredIsSaidToBeBackInForce() {
        List<AgentMessage> messages = say(new ArrayList<>(), decide(DAY_1.replace("Règle 1.\n", ""), DAY_1), "un");
        String note = decide(DAY_2, DAY_1).noteFor(messages);
        assertThat(note).contains("+ Date du jour : 2026-12-18").contains("\n+ Règle 1.\n");
    }

    @Test
    void aReturnToTheFrozenSystemCancelsTheAnnouncementsOnce() {
        List<AgentMessage> messages = say(new ArrayList<>(), decide(DAY_2, DAY_1), "un");
        Decision back = decide(DAY_1, DAY_1);
        assertThat(back.noteFor(messages)).startsWith(FrozenSystem.NOTE_RESET)
                .contains("\n- Date du jour : 2026-12-18\n").contains("\n+ Date du jour : 2026-12-17\n");
        assertThat(back.noteFor(say(messages, back, "deux"))).isNull();
        // Puis le même changement revient : il est de nouveau annoncé.
        assertThat(decide(DAY_2, DAY_1).noteFor(messages)).contains("+ Date du jour : 2026-12-18");
    }

    @Test
    void aNewBoundaryRefreezesAndCancelsAStaleAnnouncementOfTheKeptTurns() {
        List<AgentMessage> kept = say(new ArrayList<>(), decide(DAY_2, DAY_1), "un");
        String day3 = DAY_1.replace("2026-12-17", "2026-12-19");
        Decision decision = FrozenSystem.decide(text(day3), new Frozen(text(DAY_1), BOUNDARY), BOUNDARY.plusHours(1));
        assertThat(decision.action()).isEqualTo(Action.FROZEN_NEW);
        assertThat(decision.sent().value()).isEqualTo(day3);
        assertThat(decision.noteFor(kept)).startsWith(FrozenSystem.NOTE_RESET).contains("- Date du jour : 2026-12-18");
        // Une annonce gardée qui dit encore vrai ne demande rien.
        assertThat(FrozenSystem.decide(text(DAY_2), null, BOUNDARY).noteFor(kept)).isNull();
        assertThat(FrozenSystem.sameBoundary(null, BOUNDARY)).isFalse();
        assertThat(FrozenSystem.sameBoundary(null, null)).isTrue();
    }

    @Test
    void theSwitchOffSendsTheFreshSystemAndCancelsPastAnnouncements() {
        List<AgentMessage> messages = say(new ArrayList<>(), decide(DAY_1.replace("Règle 1.", "Règle X."), DAY_1), "un");
        Decision off = FrozenSystem.fresh(text(DAY_2));
        assertThat(off.sent().value()).isEqualTo(DAY_2);
        assertThat(off.freezeNow()).isFalse();
        assertThat(off.noteFor(messages)).startsWith(FrozenSystem.NOTE_RESET).contains("\n- Règle X.\n");
        assertThat(off.noteFor(List.of(AgentMessage.userText("bonjour")))).isNull();
    }

    @Test
    void aDirectiveOfTheGatewayIsNeverAnnouncedItRefreezes() {
        String fresh = DAY_1.replace("Doctrine A.", "Doctrine B.");
        Decision decision = decide(fresh, DAY_1);
        assertThat(decision.action()).isEqualTo(Action.REFROZEN);
        assertThat(decision.sent().value()).isEqualTo(fresh);
        // Une directive ajoutée ou retirée en fin de directives aussi.
        Text longer = new Text(DIRECTIVES + "Mode Plan.\n" + DAY_1.substring(DIRECTIVES.length()), 7,
                DIRECTIVES.length() + "Mode Plan.\n".length());
        assertThat(FrozenSystem.decide(longer, new Frozen(text(DAY_1), null), null).action()).isEqualTo(Action.REFROZEN);
        assertThat(FrozenSystem.decide(text(DAY_1), new Frozen(longer, null), null).action()).isEqualTo(Action.REFROZEN);
    }

    @Test
    void aWholeSectionGoneRefreezesInsteadOfBeingDeclaredRemoved() {
        String without = DAY_1.substring(0, DAY_1.indexOf("--- Conventions"));
        assertThat(decide(without, DAY_1).action()).isEqualTo(Action.REFROZEN);
        // L'inverse, une section qui apparaît, s'annonce.
        assertThat(decide(DAY_1, without).noteFor(List.of())).contains("+ Règle 1.");
    }

    @Test
    void theAnnouncementIsBoundedAtTwentyThousandCharacters() {
        int around = decide(DAY_1.replace("Règle 1.", "Règle 1.\nx"), DAY_1).noteFor(List.of()).length() - 1;
        String fits = DAY_1.replace("Règle 1.", "Règle 1.\n" + "x".repeat(20_000 - around));
        assertThat(decide(fits, DAY_1).action()).isEqualTo(Action.KEPT);
        assertThat(decide(fits, DAY_1).noteFor(List.of())).hasSize(20_000);
        String over = DAY_1.replace("Règle 1.", "Règle 1.\n" + "x".repeat(20_001 - around));
        assertThat(decide(over, DAY_1).action()).isEqualTo(Action.REFROZEN);
        assertThat(decide(over, DAY_1).sent().value()).isEqualTo(over);
        assertThat(FrozenSystem.diff("a\n".repeat(2_100), "b\n".repeat(2_100))).isNull();
    }

    @Test
    void blankLinesAloneAreNotAnnounced() {
        assertThat(decide(DAY_1 + "\n\n", DAY_1).noteFor(List.of())).isNull();
    }

    @Test
    void aRebuiltConversationGetsTheAnnouncementBackAndOnlyOnce() {
        Decision decision = decide(DAY_2, DAY_1);
        List<AgentMessage> rebuilt = new ArrayList<>(List.of(AgentMessage.userText("résumé"),
                AgentMessage.assistant(List.of(new AgentContentBlock.Text("Fait."))), AgentMessage.userText("matin"),
                AgentMessage.toolResults(List.of(new AgentContentBlock.ToolResult("t", "sortie", false)))));
        assertThat(decision.restoreMissing(rebuilt)).isTrue();
        assertThat(((AgentContentBlock.Text) rebuilt.get(2).content().get(0)).text())
                .startsWith(FrozenSystem.NOTE_HEADER).endsWith("matin");
        assertThat(rebuilt).hasSize(4);
        assertThat(decision.restoreMissing(rebuilt)).isFalse();
    }

    @Test
    void wordsOfTheUserOrOfAToolThatQuoteAnAnnouncementAreNotOne() {
        Decision decision = decide(DAY_2, DAY_1);
        String note = decision.noteFor(List.of());
        List<AgentMessage> messages = new ArrayList<>(List.of(AgentMessage.userText("je cite : " + note),
                AgentMessage.toolResults(List.of(new AgentContentBlock.ToolResult("t", note, false)))));
        assertThat(decision.noteFor(messages)).isEqualTo(note);
        // Une citation dans le message qui porte l'annonce ne la fait pas répéter à chaque appel.
        say(messages, decision, "je cite encore : " + FrozenSystem.NOTE_RESET);
        assertThat(decision.restoreMissing(messages)).isFalse();
    }
}
