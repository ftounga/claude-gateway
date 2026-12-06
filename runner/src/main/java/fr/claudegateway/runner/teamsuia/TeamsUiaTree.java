package fr.claudegateway.runner.teamsuia;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Structure l'arbre UI Automation relevé par {@code teams-uia-read.ps1} en <b>conversation</b>
 * (F-283 / SF-283-02).
 *
 * <p>La forme suit l'essai SF-283-01 du 2026-12-06 (nouveau Teams 26304, fenêtre {@code TeamsWebView}) :
 * un groupe {@code message-body-<id>} par message, porteur des paragraphes (nœuds {@code Text}) ;
 * {@code author-<id>} et {@code timestamp-<id>} portent l'auteur et la date complète ; un ancêtre de classe
 * {@code fui-ChatMyMessage} marque un message envoyé, {@code fui-ChatMessage} un message reçu. Le même
 * {@code <id>} lie les trois : c'est l'identifiant stable du message.</p>
 *
 * <p>Ce qui n'a pas pu être vérifié sur le poste (liens complets, messages enchaînés sans auteur) est traité
 * de façon défensive : la valeur d'un lien vient de son {@code ValuePattern}, à défaut de son nom ; un message
 * reçu sans {@code author-<id>} hérite de l'auteur du message reçu qui le précède (Teams n'affiche l'auteur
 * qu'au premier message d'une suite).</p>
 *
 * <p>Entrée : {@code {window, process, ms, nodes:[{d, t, n, i, c, v?}]}} — profondeur, type, nom,
 * AutomationId, classe, valeur (liens). Pur : aucun accès au système.</p>
 */
public final class TeamsUiaTree {

    /** Au plus ce nombre de messages rendus — les plus récents (bas de l'écran). */
    static final int MAX_MESSAGES = 500;
    /** Au plus ce nombre de caractères par message. */
    static final int MAX_TEXT = 20_000;

    private static final Pattern KEYED = Pattern.compile("^(message-body|author|timestamp)-(.+)$");
    private static final Set<String> INLINE = Set.of("Text", "Hyperlink");
    private static final Set<String> SECTIONS = Set.of("conversation", "conversations", "chat", "converser",
            "activité", "activity", "teams", "équipes", "calendrier", "calendar", "messagerie");
    private static final Map<String, Integer> MONTHS = Map.ofEntries(Map.entry("janvier", 1),
            Map.entry("février", 2), Map.entry("fevrier", 2), Map.entry("mars", 3), Map.entry("avril", 4),
            Map.entry("mai", 5), Map.entry("juin", 6), Map.entry("juillet", 7), Map.entry("août", 8),
            Map.entry("aout", 8), Map.entry("septembre", 9), Map.entry("octobre", 10), Map.entry("novembre", 11),
            Map.entry("décembre", 12), Map.entry("decembre", 12));
    private static final Pattern FRENCH_DATE = Pattern.compile(
            "(\\d{1,2})\\s+([a-zéûè]+)\\s+(\\d{4})\\D+?(\\d{1,2})[:h](\\d{2})");
    private static final Pattern NUMERIC_DATE = Pattern.compile(
            "(\\d{1,2})/(\\d{1,2})/(\\d{4})\\D+?(\\d{1,2})[:h](\\d{2})");

    private TeamsUiaTree() {
    }

    /** Un nœud relevé. */
    record Node(int depth, String type, String name, String automationId, String className, String value) {
    }

    /** Ce qu'aucune conversation ne contient : le script a lu Teams, mais rien qui ressemble à un message. */
    public static final class NoConversationException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        NoConversationException() {
            super("Aucune conversation ouverte dans Teams.");
        }
    }

    /**
     * @param raw    sortie décodée du script
     * @param mapper sérialiseur
     * @return la conversation structurée
     * @throws NoConversationException si aucun {@code message-body-*} n'est lu
     */
    public static ObjectNode structure(JsonNode raw, ObjectMapper mapper) {
        List<Node> nodes = nodes(raw.path("nodes"));
        int[] parents = parents(nodes);
        Map<String, Integer> byKey = new HashMap<>();
        List<Integer> bodies = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (int k = 0; k < nodes.size(); k++) {
            Matcher m = KEYED.matcher(nodes.get(k).automationId());
            if (!m.matches()) {
                continue;
            }
            byKey.putIfAbsent(m.group(1) + ":" + m.group(2), k);
            if ("message-body".equals(m.group(1)) && seen.add(m.group(2))) {
                bodies.add(k);
            }
        }
        if (bodies.isEmpty()) {
            throw new NoConversationException();
        }
        ArrayNode messages = mapper.createArrayNode();
        String lastOtherAuthor = null;
        for (int body : bodies) {
            String id = KEYED.matcher(nodes.get(body).automationId()).replaceFirst("$2");
            Boolean mine = mineOf(nodes, parents, body);
            if (mine == null) {
                Integer authorIndex = byKey.get("author:" + id);
                mine = authorIndex == null ? null : mineOf(nodes, parents, authorIndex);
            }
            boolean isMine = Boolean.TRUE.equals(mine);
            Integer authorIndex = byKey.get("author:" + id);
            String author = authorIndex == null ? null : clean(nodes.get(authorIndex).name());
            if (author == null || author.isEmpty()) {
                author = isMine ? "Moi" : lastOtherAuthor;
            }
            if (!isMine && author != null) {
                lastOtherAuthor = author;
            }
            Integer timeIndex = byKey.get("timestamp:" + id);
            String timestamp = timeIndex == null ? null : stripDot(clean(nodes.get(timeIndex).name()));

            ObjectNode message = messages.addObject();
            message.put("id", id);
            message.put("author", author);
            message.put("mine", isMine);
            message.put("timestamp", timestamp);
            message.put("timestampIso", timestamp == null ? null : isoOf(timestamp));
            message.put("text", textOf(nodes, parents, body, timestamp));
            ArrayNode links = message.putArray("links");
            linksOf(nodes, body).forEach(links::add);
            message.put("hasImage", hasImage(nodes, body));
        }
        while (messages.size() > MAX_MESSAGES) {
            messages.remove(0);
        }
        ObjectNode out = mapper.createObjectNode();
        String window = raw.path("window").asText("");
        out.put("title", titleOf(window));
        out.put("windowTitle", window);
        out.put("nodes", nodes.size());
        out.put("durationMs", raw.path("ms").asLong(0));
        out.set("messages", messages);
        return out;
    }

    // ------------------------------------------------------------------ arbre

    static List<Node> nodes(JsonNode array) {
        List<Node> nodes = new ArrayList<>();
        if (!array.isArray()) {
            return nodes;
        }
        for (JsonNode n : array) {
            nodes.add(new Node(n.path("d").asInt(0), n.path("t").asText(""), n.path("n").asText(""),
                    n.path("i").asText(""), n.path("c").asText(""),
                    n.hasNonNull("v") ? n.path("v").asText("") : null));
        }
        return nodes;
    }

    /** Parent de chaque nœud d'après les profondeurs (parcours en profondeur d'abord) ; -1 pour la racine. */
    static int[] parents(List<Node> nodes) {
        int[] parents = new int[nodes.size()];
        Deque<Integer> stack = new ArrayDeque<>();
        for (int k = 0; k < nodes.size(); k++) {
            int depth = nodes.get(k).depth();
            while (!stack.isEmpty() && nodes.get(stack.peek()).depth() >= depth) {
                stack.pop();
            }
            parents[k] = stack.isEmpty() ? -1 : stack.peek();
            stack.push(k);
        }
        return parents;
    }

    /** Fin (exclue) du sous-arbre de {@code k}. */
    private static int subtreeEnd(List<Node> nodes, int k) {
        int depth = nodes.get(k).depth();
        int end = k + 1;
        while (end < nodes.size() && nodes.get(end).depth() > depth) {
            end++;
        }
        return end;
    }

    /** L'ancêtre le plus proche dit « envoyé » ou « reçu » ; {@code null} si aucun ne le dit. */
    static Boolean mineOf(List<Node> nodes, int[] parents, int k) {
        for (int p = k; p >= 0; p = parents[p]) {
            for (String token : nodes.get(p).className().split("\\s+")) {
                if (token.startsWith("fui-ChatMyMessage")) {
                    return true;
                }
                if (token.startsWith("fui-ChatMessage")) {
                    return false;
                }
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ contenu

    /**
     * Le texte exact : les {@code Text} du corps, collés dans leur bloc (un lien au milieu d'une phrase reste
     * dans la phrase), un bloc par ligne ; un élément de liste commence par « - ». Sans {@code Text}, le nom
     * du groupe, débarrassé de la date.
     */
    static String textOf(List<Node> nodes, int[] parents, int body, String timestamp) {
        int end = subtreeEnd(nodes, body);
        List<String> lines = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        int currentBlock = Integer.MIN_VALUE;
        for (int k = body + 1; k < end; k++) {
            Node node = nodes.get(k);
            if (isKeyedOutside(node)) {
                k = subtreeEnd(nodes, k) - 1;
                continue;
            }
            boolean leafText = "Text".equals(node.type());
            boolean bareLink = "Hyperlink".equals(node.type()) && !hasTextChild(nodes, k);
            if (!leafText && !bareLink) {
                continue;
            }
            String piece = node.name();
            if (piece == null || piece.isBlank()) {
                continue;
            }
            int block = blockOf(nodes, parents, k, body);
            if (block != currentBlock) {
                if (line.length() > 0) {
                    lines.add(line.toString().strip());
                }
                line.setLength(0);
                if (block >= 0 && "ListItem".equals(nodes.get(block).type())) {
                    line.append("- ");
                }
                currentBlock = block;
            }
            append(line, piece);
        }
        if (line.length() > 0) {
            lines.add(line.toString().strip());
        }
        String text = String.join("\n", lines.stream().filter(l -> !l.isEmpty() && !"-".equals(l)).toList());
        if (text.isEmpty()) {
            text = clean(nodes.get(body).name());
            if (timestamp != null && !timestamp.isEmpty()) {
                text = text.replace(timestamp + ".", "").replace(timestamp, "").strip();
            }
        }
        return text.length() > MAX_TEXT ? text.substring(0, MAX_TEXT) + "…" : text;
    }

    /** Un {@code author-*} ou {@code timestamp-*} niché dans le corps ne fait pas partie du texte. */
    private static boolean isKeyedOutside(Node node) {
        String id = node.automationId();
        return id.startsWith("author-") || id.startsWith("timestamp-");
    }

    private static boolean hasTextChild(List<Node> nodes, int k) {
        int end = subtreeEnd(nodes, k);
        for (int j = k + 1; j < end; j++) {
            if ("Text".equals(nodes.get(j).type()) && !nodes.get(j).name().isBlank()) {
                return true;
            }
        }
        return false;
    }

    /** Le bloc d'un morceau de texte : son premier ancêtre qui n'est ni un texte ni un lien. */
    private static int blockOf(List<Node> nodes, int[] parents, int k, int body) {
        int p = parents[k];
        while (p > body && INLINE.contains(nodes.get(p).type())) {
            p = parents[p];
        }
        return p;
    }

    /** Colle deux morceaux d'une même phrase, en gardant une espace entre deux mots. */
    private static void append(StringBuilder line, String piece) {
        if (line.length() > 0) {
            char last = line.charAt(line.length() - 1);
            char first = piece.charAt(0);
            if (!Character.isWhitespace(last) && !Character.isWhitespace(first)
                    && Character.isLetterOrDigit(last) && Character.isLetterOrDigit(first)) {
                line.append(' ');
            }
        }
        line.append(piece.replace("\r\n", "\n"));
    }

    static List<String> linksOf(List<Node> nodes, int body) {
        int end = subtreeEnd(nodes, body);
        Set<String> links = new LinkedHashSet<>();
        for (int k = body + 1; k < end; k++) {
            Node node = nodes.get(k);
            if (!"Hyperlink".equals(node.type())) {
                continue;
            }
            String value = node.value() != null && !node.value().isBlank() ? node.value().strip() : null;
            String name = node.name() == null ? "" : node.name().strip();
            if (value != null) {
                links.add(value);
            } else if (!name.isEmpty()) {
                links.add(name);
            }
        }
        return List.copyOf(links);
    }

    static boolean hasImage(List<Node> nodes, int body) {
        int end = subtreeEnd(nodes, body);
        for (int k = body + 1; k < end; k++) {
            Node node = nodes.get(k);
            String name = node.name() == null ? "" : node.name().strip().toLowerCase(Locale.ROOT);
            if ("Image".equals(node.type()) || "image".equals(name) || name.startsWith("image ")) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ titre, date

    /** « Conversation | David Martin | Microsoft Teams » ⇒ « David Martin ». */
    static String titleOf(String window) {
        List<String> parts = new ArrayList<>();
        for (String part : window.split("\\s+[|\\-–]\\s+")) {
            String p = part.strip();
            if (!p.isEmpty() && !p.equalsIgnoreCase("Microsoft Teams") && !p.equalsIgnoreCase("Teams")) {
                parts.add(p);
            }
        }
        if (parts.size() > 1 && SECTIONS.contains(parts.get(0).toLowerCase(Locale.ROOT))) {
            parts.remove(0);
        }
        String title = String.join(" | ", parts);
        return title.isEmpty() ? "Conversation Teams" : title;
    }

    /** « mercredi 2 décembre 2026 10:39 » ⇒ « 2026-12-02T10:39 » ; {@code null} si illisible. */
    static String isoOf(String timestamp) {
        String lower = timestamp.toLowerCase(Locale.ROOT);
        Matcher m = FRENCH_DATE.matcher(lower);
        if (m.find()) {
            Integer month = MONTHS.get(m.group(2));
            if (month != null) {
                return iso(m.group(3), month, m.group(1), m.group(4), m.group(5));
            }
        }
        m = NUMERIC_DATE.matcher(lower);
        if (m.find()) {
            return iso(m.group(3), Integer.parseInt(m.group(2)), m.group(1), m.group(4), m.group(5));
        }
        return null;
    }

    private static String iso(String year, int month, String day, String hour, String minute) {
        int d = Integer.parseInt(day);
        int h = Integer.parseInt(hour);
        int min = Integer.parseInt(minute);
        if (month < 1 || month > 12 || d < 1 || d > 31 || h > 23 || min > 59) {
            return null;
        }
        return String.format(Locale.ROOT, "%s-%02d-%02dT%02d:%02d", year, month, d, h, min);
    }

    private static String clean(String value) {
        return value == null ? null : value.replace(' ', ' ').replace(' ', ' ').strip();
    }

    private static String stripDot(String value) {
        if (value == null) {
            return null;
        }
        return value.endsWith(".") ? value.substring(0, value.length() - 1).strip() : value;
    }
}
