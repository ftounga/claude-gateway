package fr.claudegateway.atelier;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import fr.claudegateway.agent.AgentContentBlock;
import fr.claudegateway.agent.AgentMessage;

/**
 * <b>La consigne système figée d'une conversation</b> (F-305 / SF-305-02). Mise en forme pure : aucune E/S.
 *
 * <p><b>Pourquoi.</b> Le fournisseur lie chaque bloc de raisonnement à la consigne système, aux outils et aux messages
 * qui le précèdent. La consigne est rebâtie à chaque tour et porte la date du jour, les fichiers d'instructions et le
 * sommaire de la carte : le premier tour d'une nouvelle journée écartait <b>tout</b> le raisonnement passé. Elle est
 * donc rendue une fois, renvoyée à l'identique, et ce qui a changé est dit dans le message du tour, qui fait partie du
 * ruban rejoué (F-276).</p>
 *
 * <p><b>La justesse d'abord.</b></p>
 * <ul>
 *   <li>L'annonce est <b>cumulée</b> (toujours depuis la consigne figée) et une fonction pure des deux consignes. Ce que
 *       le fil sait se lit donc dans les <b>messages envoyés</b>, jamais dans un état rangé à part : si la dernière
 *       annonce présente n'est pas celle du tour (fil résumé, tour sorti de la fenêtre, ruban perdu), elle est
 *       refaite.</li>
 *   <li>Une annonce passée devenue fausse est annulée, même quand la consigne envoyée est à jour (consigne refigée,
 *       retour à l'état initial, gel coupé).</li>
 *   <li>Les <b>directives de la passerelle</b> (rôle, doctrines, mode, droits, guides d'outils) ne sont jamais
 *       annoncées : dès que l'une change, on refige. Une permission ne dépend jamais d'un texte périmé.</li>
 * </ul>
 */
final class FrozenSystem {

    /** Au-delà, l'annonce serait plus lourde qu'utile : on refige (raisonnement passé perdu, comme avant). */
    static final int MAX_NOTE_CHARS = 20_000;
    /** Borne du calcul d'écart (lignes × lignes de la zone qui diffère). Au-delà : on refige. */
    static final long MAX_DIFF_CELLS = 4_000_000L;

    /** Le début de toute annonce ; elle ouvre toujours le texte du message qui la porte. */
    private static final String OPENING = "[Mise à jour de la consigne système";
    static final String NOTE_HEADER = OPENING + ", jointe par la passerelle. Elle prime sur la consigne système et "
            + "remplace toute mise à jour annoncée plus haut dans la conversation.\n"
            + "« - » : ligne retirée, elle n'est PLUS en vigueur, ne l'applique plus.\n"
            + "« + » : ligne ajoutée, en vigueur dès maintenant.\n"
            + "« ~ » : ligne retirée à cet endroit seulement, toujours en vigueur ailleurs dans la consigne.]\n";
    static final String NOTE_FOOTER = "[Fin de la mise à jour de la consigne système.]\n";
    static final String NOTE_RESET = OPENING + " : la consigne système est à jour et s'applique telle quelle. Les mises "
            + "à jour annoncées plus haut dans la conversation ne valent plus.]\n";
    private static final String CANCELLED_HEADER = "[Par rapport aux annonces précédentes : « - » n'est PLUS en vigueur, "
            + "« + » est de nouveau en vigueur.]\n";
    private static final String CANCELLED_FOOTER = "[Fin.]\n";
    private static final String REMOVED = "- ";
    private static final String ADDED = "+ ";
    private static final String MOVED = "~ ";

    /** Une bannière de section de la consigne : « --- Conventions du projet (CLAUDE.md) --- ». */
    private static final Pattern BANNER = Pattern.compile("^--- .+ ---$");
    private static final Pattern HEADING = Pattern.compile("^#{1,6} .+");

    /**
     * Une consigne système et ses repères.
     *
     * @param sharedPrefixChars partie commune aux terminaux d'un poste (F-301), {@code 0} = un seul bloc de cache
     * @param directivesChars   longueur du début écrit par la passerelle : rôle, doctrines, mode, droits, guides
     */
    record Text(String value, int sharedPrefixChars, int directivesChars) {

        String directives() {
            return value.substring(0, Math.max(0, Math.min(directivesChars, value.length())));
        }
    }

    /** La consigne figée d'un terminal dans un mode, et la frontière de fil sous laquelle elle l'a été. */
    record Frozen(Text text, OffsetDateTime threadStartedAt) {
    }

    enum Action {
        /** Gel coupé, contexte neuf ou panne : la consigne du tour part telle quelle, rien n'est rangé. */
        FRESH,
        /** Première consigne de la conversation dans ce mode : elle est figée. */
        FROZEN_NEW,
        /** La consigne figée part. */
        KEPT,
        /** La consigne figée ne peut pas servir (directive changée, section retirée, écart trop grand). */
        REFROZEN
    }

    /** La consigne à envoyer, et l'écart éventuel avec celle du tour. Une instance par tour. */
    static final class Decision {

        private final Action action;
        private final Text sent;
        /** L'annonce due tant que {@link #sent} part, ou {@code null} si elle dit déjà tout. */
        private final String update;
        private final Set<String> freshLines;

        private Decision(Action action, Text sent, String update, Text fresh) {
            this.action = action;
            this.sent = sent;
            this.update = update;
            this.freshLines = new HashSet<>(Arrays.asList(lines(fresh.value())));
        }

        Action action() {
            return action;
        }

        Text sent() {
            return sent;
        }

        boolean freezeNow() {
            return action == Action.FROZEN_NEW || action == Action.REFROZEN;
        }

        /**
         * Ce qu'il faut joindre à {@code messages} pour que le modèle connaisse la consigne à jour, ou {@code null} si
         * la dernière annonce présente le dit déjà.
         */
        String noteFor(List<AgentMessage> messages) {
            List<String> notes = notesIn(messages);
            String last = notes.isEmpty() ? null : notes.get(notes.size() - 1);
            if (update != null) {
                return last != null && last.startsWith(update) ? null : withCancelled(update, notes);
            }
            if (last == null || last.startsWith(NOTE_RESET) || cancelled(List.of(last), "").isEmpty()) {
                return null;
            }
            return withCancelled(NOTE_RESET, notes);
        }

        /**
         * À appeler juste avant chaque envoi : une conversation rebâtie depuis la base pendant le tour a perdu le
         * message augmenté, l'annonce reprend alors la tête du dernier message de l'utilisateur. Rend vrai si elle a
         * été rétablie.
         */
        boolean restoreMissing(List<AgentMessage> messages) {
            String note = noteFor(messages);
            if (note == null) {
                return false;
            }
            for (int i = messages.size() - 1; i >= 0; i--) {
                AgentMessage message = messages.get(i);
                List<AgentContentBlock> content = message.content();
                for (int j = 0; "user".equals(message.role()) && content != null && j < content.size(); j++) {
                    if (content.get(j) instanceof AgentContentBlock.Text text && text.text() != null) {
                        List<AgentContentBlock> changed = new ArrayList<>(content);
                        changed.set(j, new AgentContentBlock.Text(note + "\n" + text.text()));
                        messages.set(i, new AgentMessage(message.role(), changed, message.effort()));
                        return true;
                    }
                }
            }
            messages.add(AgentMessage.userText(note));
            return true;
        }

        /** L'annonce, et la liste explicite de ce que les précédentes disaient et qui ne vaut plus. */
        private String withCancelled(String note, List<String> notes) {
            Set<String> cancelled = cancelled(notes, note);
            if (cancelled.isEmpty()) {
                return note;
            }
            String whole = note + CANCELLED_HEADER + String.join("\n", cancelled) + "\n" + CANCELLED_FOOTER;
            // Trop long : l'annonce seule, qui dit déjà remplacer toutes les précédentes.
            return whole.length() > MAX_NOTE_CHARS ? note : whole;
        }

        /** Les lignes de {@code notes} contredites par la consigne à jour, sauf celles que {@code note} dit déjà. */
        private Set<String> cancelled(List<String> notes, String note) {
            Set<String> said = new HashSet<>(Arrays.asList(lines(note)));
            Set<String> cancelled = new LinkedHashSet<>();
            for (String previous : notes) {
                for (String line : lines(previous)) {
                    if (line.startsWith(ADDED) && !freshLines.contains(line.substring(ADDED.length()))) {
                        cancelled.add(REMOVED + line.substring(ADDED.length()));
                    } else if (line.startsWith(REMOVED) && freshLines.contains(line.substring(REMOVED.length()))) {
                        cancelled.add(ADDED + line.substring(REMOVED.length()));
                    }
                }
            }
            cancelled.removeAll(said);
            return cancelled;
        }
    }

    private FrozenSystem() {
    }

    /** Sans gel : la consigne du tour, telle quelle. Une annonce passée devenue fausse reste annulée. */
    static Decision fresh(Text fresh) {
        return new Decision(Action.FRESH, fresh, null, fresh);
    }

    /**
     * @param fresh           consigne bâtie pour ce tour
     * @param frozen          consigne figée du terminal dans le mode du tour, {@code null} s'il n'y en a pas
     * @param threadStartedAt frontière de fil courante (compaction, remise à zéro)
     */
    static Decision decide(Text fresh, Frozen frozen, OffsetDateTime threadStartedAt) {
        if (frozen == null || !sameBoundary(frozen.threadStartedAt(), threadStartedAt)) {
            return new Decision(Action.FROZEN_NEW, fresh, null, fresh);
        }
        if (fresh.value().equals(frozen.text().value())) {
            return new Decision(Action.KEPT, frozen.text(), null, fresh);
        }
        if (!fresh.directives().equals(frozen.text().directives())) {
            return new Decision(Action.REFROZEN, fresh, null, fresh);
        }
        List<Hunk> hunks = diff(frozen.text().value(), fresh.value());
        // Une section entière disparue peut n'être qu'une lecture manquée : ne pas l'annoncer retirée.
        if (hunks == null || hunks.stream().flatMap(h -> h.removed().stream()).anyMatch(l -> BANNER.matcher(l).matches())) {
            return new Decision(Action.REFROZEN, fresh, null, fresh);
        }
        String note = render(hunks, fresh.value());
        if (note != null && note.length() > MAX_NOTE_CHARS) {
            return new Decision(Action.REFROZEN, fresh, null, fresh);
        }
        return new Decision(Action.KEPT, frozen.text(), note, fresh);
    }

    /** Même frontière, à l'arrondi de la base près ; {@code null} compris. */
    static boolean sameBoundary(OffsetDateTime a, OffsetDateTime b) {
        if (a == null || b == null) {
            return a == b;
        }
        return Duration.between(a, b).abs().compareTo(Duration.ofMillis(1)) < 0;
    }

    /** Les annonces portées par {@code messages}, dans l'ordre, chacune arrêtée à sa fin. */
    private static List<String> notesIn(List<AgentMessage> messages) {
        List<String> notes = new ArrayList<>();
        for (AgentMessage message : messages) {
            if (!"user".equals(message.role()) || message.content() == null) {
                continue;
            }
            for (AgentContentBlock block : message.content()) {
                if (block instanceof AgentContentBlock.Text text && text.text() != null
                        && text.text().startsWith(OPENING)) {
                    String value = text.text();
                    int end = value.indexOf(NOTE_FOOTER);
                    notes.add(value.startsWith(NOTE_RESET) ? NOTE_RESET
                            : end < 0 ? value : value.substring(0, end + NOTE_FOOTER.length()));
                }
            }
        }
        return notes;
    }

    /** Des lignes retirées puis ajoutées à la même place, et la section où elles se trouvent. */
    record Hunk(String section, List<String> removed, List<String> added) {
    }

    /**
     * L'écart ligne à ligne de {@code before} à {@code after} (plus longue sous-suite commune, sur la zone qui diffère
     * seulement). {@code null} si la zone est trop grande pour être calculée.
     */
    static List<Hunk> diff(String before, String after) {
        String[] a = lines(before);
        String[] b = lines(after);
        int start = 0;
        while (start < a.length && start < b.length && a[start].equals(b[start])) {
            start++;
        }
        int endA = a.length;
        int endB = b.length;
        while (endA > start && endB > start && a[endA - 1].equals(b[endB - 1])) {
            endA--;
            endB--;
        }
        int n = endA - start;
        int m = endB - start;
        if ((long) (n + 1) * (m + 1) > MAX_DIFF_CELLS) {
            return null;
        }
        int[][] lcs = new int[n + 1][m + 1];
        for (int i = n - 1; i >= 0; i--) {
            for (int j = m - 1; j >= 0; j--) {
                lcs[i][j] = a[start + i].equals(b[start + j]) ? lcs[i + 1][j + 1] + 1
                        : Math.max(lcs[i + 1][j], lcs[i][j + 1]);
            }
        }
        List<Hunk> hunks = new ArrayList<>();
        int i = 0;
        int j = 0;
        while (i < n || j < m) {
            if (i < n && j < m && a[start + i].equals(b[start + j])) {
                i++;
                j++;
                continue;
            }
            String section = sectionOf(b, start + j);
            List<String> removed = new ArrayList<>();
            List<String> added = new ArrayList<>();
            while ((i < n || j < m) && !(i < n && j < m && a[start + i].equals(b[start + j]))) {
                if (j < m && (i == n || lcs[i][j + 1] >= lcs[i + 1][j])) {
                    added.add(b[start + j++]);
                } else {
                    removed.add(a[start + i++]);
                }
            }
            hunks.add(new Hunk(section, List.copyOf(removed), List.copyOf(added)));
        }
        return hunks;
    }

    /** La bannière et le titre sous lesquels se trouve la ligne {@code at}, ou {@code null}. */
    private static String sectionOf(String[] lines, int at) {
        String heading = null;
        for (int i = at - 1; i >= 0; i--) {
            if (BANNER.matcher(lines[i]).matches()) {
                String banner = lines[i].substring(4, lines[i].length() - 4);
                return heading == null ? banner : banner + " › " + heading;
            }
            if (heading == null && HEADING.matcher(lines[i]).matches()) {
                heading = lines[i];
            }
        }
        return heading;
    }

    /** L'annonce de {@code hunks}, ou {@code null} si seules des lignes vides ont changé. */
    static String render(List<Hunk> hunks, String fresh) {
        Set<String> inForce = new HashSet<>(Arrays.asList(lines(fresh)));
        StringBuilder note = new StringBuilder(NOTE_HEADER);
        boolean something = false;
        for (Hunk hunk : hunks) {
            StringBuilder body = new StringBuilder();
            for (String line : hunk.removed()) {
                if (!line.isBlank()) {
                    body.append(inForce.contains(line) ? MOVED : REMOVED).append(line).append('\n');
                }
            }
            for (String line : hunk.added()) {
                if (!line.isBlank()) {
                    body.append(ADDED).append(line).append('\n');
                }
            }
            if (body.isEmpty()) {
                continue;
            }
            something = true;
            if (hunk.section() != null) {
                note.append("Dans « ").append(hunk.section()).append(" » :\n");
            }
            note.append(body);
        }
        return something ? note.append(NOTE_FOOTER).toString() : null;
    }

    private static String[] lines(String text) {
        return text.split("\n", -1);
    }
}
