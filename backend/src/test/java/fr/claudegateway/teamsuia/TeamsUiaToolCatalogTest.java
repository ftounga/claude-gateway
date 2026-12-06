package fr.claudegateway.teamsuia;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/** F-283 / SF-283-05 — l'outil de l'agent : définition fixe, rendu borné aux plus récents. */
class TeamsUiaToolCatalogTest {

    private static TeamsUiaConversation.Message message(int i) {
        return new TeamsUiaConversation.Message("m" + i, "David Martin", false, "10:0" + (i % 10), null,
                "texte " + i, List.of(), false);
    }

    @Test
    void laDefinitionEstFixe() {
        assertThat(TeamsUiaToolCatalog.tool()).isSameAs(TeamsUiaToolCatalog.tool());
        assertThat(TeamsUiaToolCatalog.tool().name()).isEqualTo("teams_conversation_ouverte");
        assertThat(TeamsUiaToolCatalog.tool().description()).contains("lecture seule");
    }

    @Test
    void neRendQueLesPlusRecents() {
        List<TeamsUiaConversation.Message> messages = new ArrayList<>();
        for (int i = 1; i <= 5; i++) {
            messages.add(message(i));
        }
        TeamsUiaConversation conversation = new TeamsUiaConversation("David Martin", "Chat | David Martin", 100, 2000,
                messages);

        String text = TeamsUiaToolCatalog.render(conversation, 2);

        assertThat(text).startsWith("Conversation Teams « David Martin » — 2 messages")
                .contains("texte 4").contains("texte 5").doesNotContain("texte 3")
                .endsWith("(3 message(s) plus ancien(s) visibles non rendus)");
        assertThat(TeamsUiaToolCatalog.render(conversation, 0)).contains("texte 1").doesNotContain("non rendus");
    }
}
