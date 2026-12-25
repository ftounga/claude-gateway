package fr.claudegateway.atelier;

import java.util.ArrayList;
import java.util.List;

import fr.claudegateway.agent.AgentContentBlock;
import fr.claudegateway.agent.AgentMessage;

/**
 * <b>Ne pas rejoindre un bloc d'état inchangé</b> (F-315 / SF-315-02) : quand la copie <b>complète</b> d'un bloc est
 * déjà dans les messages envoyés, le message du tour ne porte qu'un renvoi court.
 *
 * <p><b>La justesse d'abord.</b> Seule la présence du bloc, <b>caractère pour caractère</b>, dans un message
 * utilisateur de la liste envoyée autorise le renvoi. Elle est vérifiée au montage du message, puis juste avant
 * <b>chaque</b> appel ({@link #restoreMissing}) : si la copie a disparu entre-temps (fil résumé, conversation
 * rebâtie), le bloc entier reprend la place du renvoi. Un renvoi ne contient pas le bloc : il n'est jamais pris pour
 * une copie. Tout autre cas envoie le bloc entier.</p>
 *
 * <p>Une instance par tour.</p>
 */
final class UnchangedStateBlocks {

    /** En dessous, le renvoi ne ferait rien gagner. */
    static final int MIN_CHARS = 1_500;
    /** Une copie plus lointaine n'est pas invoquée : le bloc repart entier, donc au plus tous les 4 messages. */
    static final int MAX_USER_MESSAGES_BACK = 4;

    private record Replaced(String block, String marker) {
    }

    private final List<Replaced> replaced = new ArrayList<>();

    /**
     * {@code consigne} avec un renvoi à la place de {@code block} si sa copie complète est dans {@code replayed},
     * inchangée sinon.
     */
    String reference(String label, String block, String consigne, List<AgentMessage> replayed) {
        if (block == null || block.length() < MIN_CHARS || !consigne.contains(block)
                || !presentNearby(block, replayed, replayed.size(), MAX_USER_MESSAGES_BACK)) {
            return consigne;
        }
        String marker = marker(label);
        replaced.add(new Replaced(block, marker));
        return consigne.replace(block, marker);
    }

    /**
     * À appeler juste avant chaque envoi : rétablit, dans le dernier message qui porte le renvoi, tout bloc dont la
     * copie complète n'est plus dans un message antérieur de {@code messages}. Rend le nombre de blocs rétablis.
     */
    int restoreMissing(List<AgentMessage> messages) {
        int restored = 0;
        for (Replaced entry : List.copyOf(replaced)) {
            int at = lastCarrying(entry.marker(), messages);
            if (at < 0 || presentNearby(entry.block(), messages, at, Integer.MAX_VALUE)) {
                continue;
            }
            messages.set(at, withText(messages.get(at), entry.marker(), entry.block()));
            replaced.remove(entry);
            restored++;
        }
        return restored;
    }

    int referenced() {
        return replaced.size();
    }

    /** Le renvoi : il nomme le bloc, dit où est la copie et qu'elle fait foi. */
    static String marker(String label) {
        return "[" + label + " : inchangé, au caractère près, depuis la copie complète jointe à un message précédent "
                + "de cette conversation. Cette copie est à jour : relis-la là-haut et appuie-toi dessus comme si elle "
                + "était ici.]\n\n";
    }

    /**
     * La copie complète est-elle dans les messages qui précèdent {@code before} ? Elle doit être la <b>dernière</b>
     * version de ce bloc : une version différente jointe après elle (même première ligne) la disqualifie, sinon le
     * renvoi désignerait la mauvaise.
     */
    private static boolean presentNearby(String block, List<AgentMessage> messages, int before, int maxUserMessages) {
        String head = block.substring(0, block.indexOf('\n') < 0 ? block.length() : block.indexOf('\n'));
        int userMessages = 0;
        for (int i = before - 1; i >= 0; i--) {
            AgentMessage message = messages.get(i);
            if (!"user".equals(message.role()) || message.content() == null) {
                continue;
            }
            boolean spoken = false;
            for (AgentContentBlock content : message.content()) {
                if (content instanceof AgentContentBlock.Text text && text.text() != null) {
                    spoken = true;
                    if (text.text().contains(block)) {
                        return true;
                    }
                    if (text.text().contains(head)) {
                        return false;
                    }
                }
            }
            if (spoken && ++userMessages >= maxUserMessages) {
                return false;
            }
        }
        return false;
    }

    private static int lastCarrying(String marker, List<AgentMessage> messages) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            AgentMessage message = messages.get(i);
            if ("user".equals(message.role()) && message.content() != null && message.content().stream()
                    .anyMatch(c -> c instanceof AgentContentBlock.Text t && t.text() != null
                            && t.text().contains(marker))) {
                return i;
            }
        }
        return -1;
    }

    private static AgentMessage withText(AgentMessage message, String marker, String block) {
        List<AgentContentBlock> content = new ArrayList<>(message.content().size());
        for (AgentContentBlock c : message.content()) {
            content.add(c instanceof AgentContentBlock.Text t && t.text() != null
                    ? new AgentContentBlock.Text(t.text().replace(marker, block)) : c);
        }
        return new AgentMessage(message.role(), content);
    }
}
