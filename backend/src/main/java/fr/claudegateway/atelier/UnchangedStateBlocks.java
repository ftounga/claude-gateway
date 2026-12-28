package fr.claudegateway.atelier;

import java.util.ArrayList;
import java.util.List;

import fr.claudegateway.agent.AgentContentBlock;
import fr.claudegateway.agent.AgentMessage;
import fr.claudegateway.atelier.actions.AccesRegistryService;
import fr.claudegateway.atelier.actions.TerminalActionTurnNote;
import fr.claudegateway.atelier.agents.NamedAgentPrompts;

/**
 * <b>Ne pas rejoindre un bloc d'état inchangé</b> (F-315 / SF-315-02) : quand la copie <b>complète</b> d'un bloc est
 * déjà dans les messages envoyés, le message du tour ne porte qu'un renvoi court.
 *
 * <p><b>La justesse d'abord.</b> Seule la présence du bloc, <b>caractère pour caractère</b>, dans le texte d'un message
 * utilisateur de la liste envoyée autorise le renvoi. Elle est vérifiée au montage du message, puis juste avant
 * <b>chaque</b> appel ({@link #restoreMissing}) : si la copie a disparu entre-temps (fil résumé, conversation
 * rebâtie), le bloc entier revient. Un renvoi ne contient pas le bloc : il n'est jamais pris pour une copie. Tout autre
 * cas envoie le bloc entier.</p>
 *
 * <p>Une instance par tour.</p>
 */
final class UnchangedStateBlocks {

    /** En dessous, le renvoi ne ferait rien gagner. */
    static final int MIN_CHARS = 1_500;
    /** Une copie plus lointaine n'est pas invoquée : le bloc repart entier, donc au plus tous les 4 messages. */
    static final int MAX_USER_MESSAGES_BACK = 4;

    /** Les blocs concernés. */
    enum Kind {
        SUBJECT_STATE("État courant du sujet et skills", AtelierChatService.SUBJECT_STATE_HEADER,
                List.of(AtelierChatService.SKILLS_HEADER, NamedAgentPrompts.CATALOG_HEADER)),
        PENDING_ACTIONS("Attentes ouvertes", TerminalActionTurnNote.HEADER,
                List.of(AccesRegistryService.TURN_HEADER));

        private final String label;
        /** Le début du bloc. Un bloc qui commence autrement (skills seuls, accès seuls) repart toujours entier. */
        private final String opening;
        /** Ce qui, juste après la copie, montre que le bloc d'alors était plus long : ce n'est pas le même. */
        private final List<String> sequels;

        Kind(String label, String opening, List<String> sequels) {
            this.label = label;
            this.opening = opening;
            this.sequels = sequels;
        }

        /** Le renvoi : il nomme le bloc, dit où est la copie et qu'elle fait foi. */
        String marker() {
            return "[" + label + " : inchangé, au caractère près, depuis la copie complète jointe à un message "
                    + "précédent de cette conversation. Cette copie est à jour : relis-la là-haut et appuie-toi dessus "
                    + "comme si elle était ici.]\n\n";
        }
    }

    private record Replaced(Kind kind, String block) {
    }

    private final List<Replaced> replaced = new ArrayList<>();

    /**
     * {@code consigne} avec un renvoi à la place de {@code block} si sa copie complète est dans {@code replayed},
     * inchangée sinon.
     */
    String reference(Kind kind, String block, String consigne, List<AgentMessage> replayed) {
        if (block == null || block.length() < MIN_CHARS || !block.startsWith(kind.opening)
                || !consigne.contains(block) || !present(kind, block, replayed, MAX_USER_MESSAGES_BACK)) {
            return consigne;
        }
        replaced.add(new Replaced(kind, block));
        return replaceFirst(consigne, block, kind.marker());
    }

    /**
     * À appeler juste avant chaque envoi : rétablit tout bloc dont la copie complète n'est plus dans {@code messages}.
     * Il reprend la place du renvoi ; si le renvoi a disparu lui aussi (conversation rebâtie depuis la base, où le
     * message du tour est la parole nue), il est joint en tête du dernier message de l'utilisateur. Rend le nombre de
     * blocs rétablis.
     */
    int restoreMissing(List<AgentMessage> messages) {
        int restored = 0;
        for (Replaced entry : replaced) {
            // L'entrée est gardée une fois rétablie : une seconde reconstruction pourrait reperdre le bloc.
            if (present(entry.kind(), entry.block(), messages, Integer.MAX_VALUE)) {
                continue;
            }
            int last = lastCarrying("", messages);
            if (last < 0) {
                continue;
            }
            // Un renvoi plus haut est celui d'un tour passé : c'est le dernier message qui doit porter le bloc.
            String marker = entry.kind().marker();
            boolean carries = userTexts(messages.get(last)).stream().anyMatch(t -> t.contains(marker));
            messages.set(last, withText(messages.get(last), carries ? marker : "", entry.block()));
            restored++;
        }
        return restored;
    }

    int referenced() {
        return replaced.size();
    }

    /**
     * La copie complète est-elle dans {@code messages} ? Elle doit être la <b>dernière</b> version de ce bloc : une
     * version différente jointe après elle la disqualifie, sinon le renvoi désignerait la mauvaise.
     */
    private static boolean present(Kind kind, String block, List<AgentMessage> messages, int maxUserMessages) {
        int userMessages = 0;
        for (int i = messages.size() - 1; i >= 0; i--) {
            boolean spoken = false;
            List<String> texts = userTexts(messages.get(i));
            for (int j = texts.size() - 1; j >= 0; j--) {
                String text = texts.get(j);
                spoken = true;
                int version = text.lastIndexOf(kind.opening);
                if (version >= 0) {
                    return text.startsWith(block, version)
                            && kind.sequels.stream().noneMatch(s -> text.startsWith(s, version + block.length()));
                }
            }
            if (spoken && ++userMessages >= maxUserMessages) {
                return false;
            }
        }
        return false;
    }

    /** Les textes d'un message utilisateur. Un résultat d'outil ou une réponse du modèle n'est jamais une copie. */
    private static List<String> userTexts(AgentMessage message) {
        if (!"user".equals(message.role()) || message.content() == null) {
            return List.of();
        }
        List<String> texts = new ArrayList<>();
        for (AgentContentBlock content : message.content()) {
            if (content instanceof AgentContentBlock.Text text && text.text() != null) {
                texts.add(text.text());
            }
        }
        return texts;
    }

    private static int lastCarrying(String part, List<AgentMessage> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (userTexts(messages.get(i)).stream().anyMatch(t -> t.contains(part))) {
                return i;
            }
        }
        return -1;
    }

    /** Le message, {@code part} remplacé par {@code block} dans le premier texte qui le porte ({@code ""} = en tête). */
    private static AgentMessage withText(AgentMessage message, String part, String block) {
        List<AgentContentBlock> content = new ArrayList<>(message.content());
        for (int i = 0; i < content.size(); i++) {
            if (content.get(i) instanceof AgentContentBlock.Text t && t.text() != null && t.text().contains(part)) {
                content.set(i, new AgentContentBlock.Text(replaceFirst(t.text(), part, block)));
                break;
            }
        }
        return new AgentMessage(message.role(), content, message.effort());
    }

    /** Une seule occurrence : la parole de l'utilisateur, plus loin, n'est jamais retouchée. */
    private static String replaceFirst(String text, String part, String by) {
        int at = text.indexOf(part);
        return at < 0 ? text : text.substring(0, at) + by + text.substring(at + part.length());
    }
}
