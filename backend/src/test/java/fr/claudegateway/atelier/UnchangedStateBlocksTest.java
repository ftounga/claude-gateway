package fr.claudegateway.atelier;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import fr.claudegateway.agent.AgentContentBlock;
import fr.claudegateway.agent.AgentMessage;
import fr.claudegateway.atelier.UnchangedStateBlocks.Kind;
import fr.claudegateway.atelier.actions.AccesRegistryService;
import fr.claudegateway.atelier.actions.TerminalActionTurnNote;
import fr.claudegateway.atelier.agents.NamedAgentPrompts;

/** F-315 / SF-315-02 : le renvoi n'est posé, puis gardé, que si la copie complète est dans les messages envoyés. */
class UnchangedStateBlocksTest {

    private static final String BLOCK = state("a");
    private static final String MARKER = Kind.SUBJECT_STATE.marker();

    private final UnchangedStateBlocks blocks = new UnchangedStateBlocks();

    private static String state(String fill) {
        return AtelierChatService.SUBJECT_STATE_HEADER + fill.repeat(UnchangedStateBlocks.MIN_CHARS) + "\n\n";
    }

    private static AgentMessage answer() {
        return AgentMessage.assistant(List.of(new AgentContentBlock.Text("réponse")));
    }

    private static List<AgentMessage> thread(String... userTexts) {
        List<AgentMessage> messages = new ArrayList<>();
        for (String text : userTexts) {
            messages.add(AgentMessage.userText(text));
            messages.add(answer());
        }
        return messages;
    }

    private String reference(String block, List<AgentMessage> replayed) {
        return blocks.reference(Kind.SUBJECT_STATE, block, block + "question", replayed);
    }

    @Test
    void anUnchangedBlockWhoseCopyIsPresentBecomesAReference() {
        assertThat(reference(BLOCK, thread(BLOCK + "avant"))).isEqualTo(MARKER + "question");
        assertThat(blocks.referenced()).isEqualTo(1);
    }

    @Test
    void theWholeBlockGoesAgainWhenTheProofIsMissing() {
        String whole = BLOCK + "question";
        // Fil vide, contexte neuf, tour sorti de la fenêtre, ruban absent : la copie n'est pas dans les messages.
        assertThat(reference(BLOCK, List.of())).isEqualTo(whole);
        assertThat(reference(BLOCK, thread("parole nue"))).isEqualTo(whole);
        // Un caractère de différence, ou une copie coupée.
        assertThat(reference(BLOCK, thread(state("b")))).isEqualTo(whole);
        assertThat(reference(BLOCK, thread(BLOCK.substring(0, BLOCK.length() - 10)))).isEqualTo(whole);
        assertThat(blocks.referenced()).isZero();
    }

    @Test
    void aCopyThatWasOnlySummarisedOrQuotedIsNotACopy() {
        String whole = BLOCK + "question";
        // Le résumé du fil parle de l'état sans le porter.
        assertThat(reference(BLOCK, thread("Résumé : l'état courant du sujet disait " + "a".repeat(2_000))))
                .isEqualTo(whole);
        // Une réponse du modèle qui cite le bloc.
        assertThat(reference(BLOCK, List.of(AgentMessage.assistant(List.of(new AgentContentBlock.Text(BLOCK))))))
                .isEqualTo(whole);
        // Un résultat d'outil : le fournisseur peut le nettoyer (clear_tool_uses) sans que la passerelle le voie.
        assertThat(reference(BLOCK, List.of(AgentMessage.toolResults(
                List.of(new AgentContentBlock.ToolResult("t1", BLOCK, false)))))).isEqualTo(whole);
        assertThat(blocks.referenced()).isZero();
    }

    @Test
    void anotherVersionJoinedAfterTheCopyDisqualifiesIt() {
        // A, puis B, puis A de nouveau : « inchangé depuis plus haut » désignerait B.
        assertThat(reference(BLOCK, thread(BLOCK, state("b")))).isEqualTo(BLOCK + "question");
    }

    @Test
    void aCopyThatWasLongerIsAnotherVersion() {
        // Les skills ou les agents annoncés alors ont disparu : le renvoi les dirait toujours là.
        assertThat(reference(BLOCK, thread(BLOCK + AtelierChatService.SKILLS_HEADER + "- x\n")))
                .isEqualTo(BLOCK + "question");
        assertThat(reference(BLOCK, thread(BLOCK + NamedAgentPrompts.CATALOG_HEADER + "- x\n")))
                .isEqualTo(BLOCK + "question");
        // STATE.md a disparu, restent les skills : le renvoi affirmerait un état qui n'existe plus.
        String skills = AtelierChatService.SKILLS_HEADER + "s".repeat(2_000);
        assertThat(reference(skills, thread(BLOCK + skills))).isEqualTo(skills + "question");
    }

    @Test
    void pendingActionsFollowTheSameRule() {
        String pending = TerminalActionTurnNote.HEADER + "p".repeat(2_000) + "\n";
        String access = AccesRegistryService.TURN_HEADER + "r".repeat(2_000) + "\n";

        assertThat(blocks.reference(Kind.PENDING_ACTIONS, pending, pending + BLOCK, thread(pending + BLOCK)))
                .isEqualTo(Kind.PENDING_ACTIONS.marker() + BLOCK);
        // Plus d'attente ouverte, seul le registre des accès reste ; ou l'inverse.
        assertThat(blocks.reference(Kind.PENDING_ACTIONS, access, access + "q", thread(pending + access)))
                .isEqualTo(access + "q");
        assertThat(blocks.reference(Kind.PENDING_ACTIONS, pending, pending + "q", thread(pending + access)))
                .isEqualTo(pending + "q");
    }

    @Test
    void aReferenceIsNeverTakenForACopyAndADistantCopyIsRefreshed() {
        assertThat(reference(BLOCK, thread(MARKER + "x"))).isEqualTo(BLOCK + "question");
        assertThat(reference(BLOCK, thread(BLOCK, MARKER, MARKER, MARKER))).isEqualTo(MARKER + "question");
        assertThat(reference(BLOCK, thread(BLOCK, MARKER, MARKER, MARKER, MARKER))).isEqualTo(BLOCK + "question");
    }

    @Test
    void aSmallBlockIsAlwaysJoined() {
        String small = AtelierChatService.SUBJECT_STATE_HEADER + "court\n";
        assertThat(reference(small, thread(small))).isEqualTo(small + "question");
    }

    @Test
    void theUsersOwnWordsAreNeverRewritten() {
        assertThat(blocks.reference(Kind.SUBJECT_STATE, BLOCK, BLOCK + "je colle : " + BLOCK, thread(BLOCK)))
                .isEqualTo(MARKER + "je colle : " + BLOCK);
    }

    @Test
    void theWholeBlockTakesTheReferencesPlaceWhenTheCopyLeavesTheMessages() {
        List<AgentMessage> replayed = thread(BLOCK + "avant");
        String consigne = reference(BLOCK, replayed);
        List<AgentMessage> sent = new ArrayList<>(replayed);
        sent.add(AgentMessage.userText(consigne));

        assertThat(blocks.restoreMissing(sent)).isZero();
        assertThat(sent.get(2)).isEqualTo(AgentMessage.userText(consigne));

        // Le fil est résumé pendant le tour.
        List<AgentMessage> rebuilt = new ArrayList<>(List.of(AgentMessage.userText("résumé"), answer(),
                AgentMessage.userText(consigne)));
        assertThat(blocks.restoreMissing(rebuilt)).isEqualTo(1);
        assertThat(rebuilt.get(2)).isEqualTo(AgentMessage.userText(BLOCK + "question"));
        assertThat(blocks.restoreMissing(rebuilt)).isZero();
    }

    @Test
    void theWholeBlockIsJoinedWhenTheReferenceItselfIsGone() {
        reference(BLOCK, thread(BLOCK));
        // Rebâti depuis la base : la parole nue, et le renvoi d'un tour PASSÉ dont la copie est résumée.
        for (int rebuild = 0; rebuild < 2; rebuild++) {
            List<AgentMessage> rebuilt = thread("résumé", MARKER + "avant");
            rebuilt.add(AgentMessage.userText("question"));
            assertThat(blocks.restoreMissing(rebuilt)).isEqualTo(1);
            assertThat(rebuilt.get(2)).isEqualTo(AgentMessage.userText(MARKER + "avant"));
            assertThat(rebuilt.get(4)).isEqualTo(AgentMessage.userText(BLOCK + "question"));
        }
    }
}
