package fr.claudegateway.atelier;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import fr.claudegateway.agent.AgentContentBlock;
import fr.claudegateway.agent.AgentMessage;

/** F-315 / SF-315-02 : le renvoi n'est posé, puis gardé, que si la copie complète est dans les messages envoyés. */
class UnchangedStateBlocksTest {

    private static final String LABEL = "État";
    private static final String BLOCK = block("a");
    private static final String MARKER = UnchangedStateBlocks.marker(LABEL);

    private final UnchangedStateBlocks blocks = new UnchangedStateBlocks();

    private static String block(String fill) {
        return "--- État courant ---\n" + fill.repeat(UnchangedStateBlocks.MIN_CHARS) + "\n\n";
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
        return blocks.reference(LABEL, block, block + "question", replayed);
    }

    @Test
    void anUnchangedBlockWhoseCopyIsPresentBecomesAReference() {
        assertThat(reference(BLOCK, thread(BLOCK + "avant"))).isEqualTo(MARKER + "question");
    }

    @Test
    void theWholeBlockGoesAgainWhenTheProofIsMissing() {
        String whole = BLOCK + "question";
        // Fil vide, contexte neuf, tour sorti de la fenêtre, ruban absent : la copie n'est pas dans les messages.
        assertThat(reference(BLOCK, List.of())).isEqualTo(whole);
        assertThat(reference(BLOCK, thread("parole nue"))).isEqualTo(whole);
        // Un caractère de différence, ou une copie coupée.
        assertThat(reference(BLOCK, thread(block("b")))).isEqualTo(whole);
        assertThat(reference(BLOCK, thread(BLOCK.substring(0, BLOCK.length() - 10)))).isEqualTo(whole);
        // Une réponse du modèle qui cite le bloc n'est pas une copie jointe.
        assertThat(reference(BLOCK, List.of(AgentMessage.assistant(List.of(new AgentContentBlock.Text(BLOCK))))))
                .isEqualTo(whole);
        assertThat(blocks.referenced()).isZero();
    }

    @Test
    void anotherVersionJoinedAfterTheCopyDisqualifiesIt() {
        // A, puis B, puis A de nouveau : « inchangé depuis plus haut » désignerait B.
        assertThat(reference(BLOCK, thread(BLOCK, block("b")))).isEqualTo(BLOCK + "question");
    }

    @Test
    void aReferenceIsNeverTakenForACopyAndADistantCopyIsRefreshed() {
        assertThat(reference(BLOCK, thread(MARKER + "x"))).isEqualTo(BLOCK + "question");
        assertThat(reference(BLOCK, thread(BLOCK, MARKER, MARKER, MARKER))).isEqualTo(MARKER + "question");
        assertThat(reference(BLOCK, thread(BLOCK, MARKER, MARKER, MARKER, MARKER))).isEqualTo(BLOCK + "question");
    }

    @Test
    void aSmallBlockIsAlwaysJoined() {
        assertThat(reference("--- court ---\n", thread("--- court ---\n"))).isEqualTo("--- court ---\nquestion");
    }

    @Test
    void theWholeBlockComesBackWhenTheCopyLeavesTheMessages() {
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
}
