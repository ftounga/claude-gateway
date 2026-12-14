package fr.claudegateway.runner.teamsuia;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * <b>Relever les conversations Teams non lues en un geste</b> (F-299 / SF-299-01), par l'accessibilité Windows.
 *
 * <p>{@link #list()} lit le panneau des conversations ({@code teams-uia-list.ps1}, lecture seule) et le classe.
 * {@link #sweep(JsonNode)} ouvre une à une les conversations <b>non lues</b> ({@code teams-uia-select.ps1},
 * {@code SelectionItemPattern.Select()}), vérifie chaque bascule par le titre de la fenêtre, relève chacune avec la
 * portée « dernière lecture » de F-298 ({@code teams-uia-history.ps1}), puis <b>revient sur la conversation
 * d'origine dans un {@code finally}</b> et le vérifie. Effets de bord mesurés et acceptés (cadrage F-299, D1/D2) :
 * Teams passe au premier plan pendant le geste ; les conversations relevées passent « lues ».</p>
 *
 * <p>Les noms reconnus sont ceux mesurés sur Teams 2.x en français (cadrage F-299).</p>
 */
public final class TeamsUiaUnread {

    static final String LIST_SCRIPT = "teams-uia-list.ps1";
    static final String SELECT_SCRIPT = "teams-uia-select.ps1";
    static final String HISTORY_SCRIPT = "teams-uia-history.ps1";

    /** Au plus ce nombre de conversations ouvertes par geste (les plus récentes, ordre de la liste). */
    static final int MAX_CONVERSATIONS = 15;
    /** Messages relevés au plus par conversation (les plus récents). */
    static final int PER_CONVERSATION_MAX = 20;
    static final int PER_CONVERSATION_SECONDS = 20;
    static final int FLOOR_DAYS = 7;
    /** Budget des ouvertures (le retour à l'origine vient en plus). */
    static final long BUDGET_MS = 170_000L;
    /** Aucune conversation n'est commencée s'il reste moins que ce délai. */
    static final long MIN_REMAINING_MS = 12_000L;
    static final long LIST_TIMEOUT_MS = 25_000L;
    static final long SELECT_TIMEOUT_MS = 20_000L;
    /** Estimation annoncée avant le geste (mesurée le 14/12 : ≈ 6 s fixes + ≈ 9 s par conversation). */
    static final int ESTIMATE_FIXED_S = 6;
    static final int ESTIMATE_PER_CONVERSATION_S = 9;

    private static final Pattern CHAT = Pattern.compile(
            "^(Message non lu\\s+)?Conversation (instantanée|de groupe|de la réunion)\\s+(.*)$", Pattern.DOTALL);
    private static final Pattern HIDDEN = Pattern.compile("^Voir plus\\s+(\\d+)\\s+Conversation", Pattern.CASE_INSENSITIVE);
    private static final Pattern MARKERS = Pattern.compile(
            "\\s+(Mention arobase.*|Tout le monde à la mention.*|A épinglé des messages.*|Comporte un menu contextuel.*)$");
    private static final List<String> PRESENCES = List.of("Absent du bureau", "De retour bientôt", "En communication",
            "En présentation", "En réunion", "Ne pas déranger", "Apparaître absent", "Apparaître hors ligne",
            "Hors ligne", "Disponible", "Occupé", "Absent");
    private static final String QUICK_VIEWS = "vues rapides";

    /** Lance un script PowerShell du runner et rend son JSON (ou échoue avec un code lisible). */
    @FunctionalInterface
    interface Scripts {
        JsonNode run(String script, ObjectNode params, long timeoutMs) throws ScriptFailure;
    }

    /** Un script a échoué : code ({@code teams_closed}, {@code not_found}, {@code timeout}…) et message lisible. */
    static final class ScriptFailure extends Exception {
        private static final long serialVersionUID = 1L;
        private final String code;

        ScriptFailure(String code, String message) {
            super(message);
            this.code = code;
        }

        String code() {
            return code;
        }
    }

    /** Le relevé ne peut pas commencer (rien n'a bougé dans Teams). */
    static final class Refused extends Exception {
        private static final long serialVersionUID = 1L;
        private final String code;

        Refused(String code, String message) {
            super(message);
            this.code = code;
        }

        String code() {
            return code;
        }
    }

    /** Un élément du panneau, tel que le script le rend. */
    record Item(String name, String aid, int depth, boolean offscreen) {
    }

    /** Une conversation reconnue. */
    record Entry(String name, String aid, String label, String type, boolean unread, boolean mention) {
    }

    /** Le panneau classé. */
    record Listing(String window, List<Entry> conversations, Entry origin, int channels, int hidden) {

        List<Entry> unread() {
            return conversations.stream().filter(Entry::unread).toList();
        }
    }

    private final Scripts scripts;
    private final ObjectMapper mapper;
    private final LongSupplier clock;

    TeamsUiaUnread(Scripts scripts, ObjectMapper mapper, LongSupplier clock) {
        this.scripts = scripts;
        this.mapper = mapper;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ liste

    /** La liste des non lues, sans rien ouvrir : {@code {originTitle, originFound, conversations, …}}. */
    ObjectNode list() throws ScriptFailure {
        Listing listing = read();
        List<Entry> unread = listing.unread();
        List<Entry> kept = unread.subList(0, Math.min(MAX_CONVERSATIONS, unread.size()));
        ObjectNode out = mapper.createObjectNode();
        out.put("originTitle", TeamsUiaTree.titleOf(listing.window()));
        out.put("originFound", listing.origin() != null);
        ArrayNode conversations = out.putArray("conversations");
        for (Entry entry : kept) {
            conversations.add(entryNode(entry));
        }
        out.put("overCap", unread.size() - kept.size());
        out.put("hidden", listing.hidden());
        out.put("channels", listing.channels());
        out.put("estimateSeconds", estimateSeconds(kept.size()));
        return out;
    }

    static int estimateSeconds(int conversations) {
        return conversations == 0 ? 0 : ESTIMATE_FIXED_S + ESTIMATE_PER_CONVERSATION_S * conversations;
    }

    private Listing read() throws ScriptFailure {
        JsonNode raw = scripts.run(LIST_SCRIPT, mapper.createObjectNode(), LIST_TIMEOUT_MS);
        List<Item> items = new ArrayList<>();
        for (JsonNode node : raw.path("items")) {
            items.add(new Item(node.path("n").asText(""), node.path("a").asText(""), node.path("d").asInt(0),
                    node.path("o").asBoolean(false)));
        }
        return classify(raw.path("window").asText(""), items);
    }

    /**
     * Classe le panneau : conversations (hors « Vues rapides »), canaux non lus comptés, non lues masquées derrière
     * « Voir plus » comptées, origine = la conversation dont le nom contient le titre court de la fenêtre.
     */
    static Listing classify(String window, List<Item> items) {
        int sectionDepth = items.stream().mapToInt(Item::depth).min().orElse(0);
        String section = "";
        List<Entry> conversations = new ArrayList<>();
        Set<String> labels = new LinkedHashSet<>();
        int channels = 0;
        int hidden = 0;
        for (Item item : items) {
            String name = item.name() == null ? "" : item.name().strip();
            if (item.depth() == sectionDepth) {
                section = name.toLowerCase(Locale.ROOT);
                continue;
            }
            if (section.startsWith(QUICK_VIEWS)) {
                continue;
            }
            Matcher hiddenMatch = HIDDEN.matcher(name);
            if (hiddenMatch.find()) {
                hidden += Integer.parseInt(hiddenMatch.group(1));
                continue;
            }
            if (name.startsWith("Teams et canaux") && name.contains(" Canal ")) {
                if (name.contains("Non lu")) {
                    channels++;
                }
                continue;
            }
            Matcher chat = CHAT.matcher(name);
            if (!chat.matches()) {
                continue;
            }
            String label = labelOf(chat.group(3));
            boolean mention = name.contains("Mention arobase") || name.contains("à la mention");
            boolean unread = chat.group(1) != null || mention;
            if (label.isEmpty() || !labels.add(label.toLowerCase(Locale.ROOT))) {
                continue; // Favoris et Conversations portent la même : une seule fois
            }
            conversations.add(new Entry(name, item.aid(), label, typeOf(chat.group(2)), unread, mention));
        }
        return new Listing(window, List.copyOf(conversations), originOf(window, conversations), channels, hidden);
    }

    static String typeOf(String kind) {
        return switch (kind) {
            case "instantanée" -> "person";
            case "de groupe" -> "group";
            default -> "meeting";
        };
    }

    /** Le titre sans marqueurs de fin ni présence : « COELHO Emilie En communication » ⇒ « COELHO Emilie ». */
    static String labelOf(String rest) {
        String label = rest == null ? "" : rest.strip();
        label = MARKERS.matcher(label).replaceFirst("").strip();
        for (String presence : PRESENCES) {
            if (label.endsWith(" " + presence)) {
                label = label.substring(0, label.length() - presence.length()).strip();
                break;
            }
        }
        return label;
    }

    private static Entry originOf(String window, List<Entry> conversations) {
        String title = TeamsUiaTree.titleOf(window == null ? "" : window);
        if (title.isBlank() || "Conversation Teams".equals(title)) {
            return null;
        }
        for (Entry entry : conversations) {
            if (matches(entry.name(), title)) {
                return entry;
            }
        }
        return null;
    }

    /**
     * La fenêtre montre-t-elle cette conversation ? Le titre court (F-283) est contenu dans le nom de l'élément — ou,
     * pour un groupe sans nom (« CALUGARU Adrian, ERRAJI othmane… +4 »), son début avant la virgule.
     */
    static boolean matches(String itemName, String shortTitle) {
        String name = normalize(itemName);
        String title = normalize(shortTitle);
        if (title.isEmpty()) {
            return false;
        }
        if (name.contains(title)) {
            return true;
        }
        int comma = title.indexOf(',');
        return comma > 2 && name.contains(title.substring(0, comma).strip());
    }

    private static String normalize(String text) {
        return text == null ? "" : text.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    // ------------------------------------------------------------------ relevé

    /**
     * Ouvre chaque non lue, la relève, revient à l'origine (toujours tenté, vérifié par le titre exact).
     *
     * @param knownIds identifiants déjà envoyés au sujet (arrêt « dernière lecture »)
     * @throws Refused     origine introuvable : rien n'a été ouvert
     * @throws ScriptFailure la liste elle-même n'a pas pu être lue (Teams fermé…)
     */
    ObjectNode sweep(JsonNode knownIds) throws Refused, ScriptFailure {
        long start = clock.getAsLong();
        Listing listing = read();
        if (listing.origin() == null) {
            throw new Refused("origin_unknown", "Ouvrez une conversation dans Teams (pas un canal ni le calendrier)"
                    + " puis relancez : c'est là que Teams reviendra.");
        }
        List<Entry> unread = listing.unread();
        List<Entry> kept = unread.subList(0, Math.min(MAX_CONVERSATIONS, unread.size()));
        ObjectNode out = mapper.createObjectNode();
        ArrayNode conversations = out.putArray("conversations");
        ArrayNode budgetSkipped = out.putArray("budgetSkipped");
        String originWindow = listing.window();
        boolean moved = false;
        try {
            for (Entry entry : kept) {
                long remaining = BUDGET_MS - (clock.getAsLong() - start);
                if (remaining < MIN_REMAINING_MS) {
                    budgetSkipped.add(entry.label());
                    continue;
                }
                moved = true;
                conversations.add(relever(entry, knownIds, remaining));
            }
        } finally {
            ObjectNode origin = out.putObject("origin");
            origin.put("title", TeamsUiaTree.titleOf(originWindow));
            origin.put("restored", !moved || back(listing.origin(), originWindow));
        }
        out.put("overCap", unread.size() - kept.size());
        out.put("hidden", listing.hidden());
        out.put("channels", listing.channels());
        out.put("durationMs", clock.getAsLong() - start);
        return out;
    }

    /** Une conversation : ouvrir, vérifier, relever. Toute erreur est nommée dans le groupe. */
    private ObjectNode relever(Entry entry, JsonNode knownIds, long remainingMs) {
        ObjectNode group = entryNode(entry);
        try {
            JsonNode selected = select(entry);
            String window = selected.path("title").asText("");
            if (!selected.path("changed").asBoolean(false)
                    || !matches(entry.name(), TeamsUiaTree.titleOf(window))) {
                return failed(group, "la conversation ne s'est pas ouverte (titre de la fenêtre : « "
                        + TeamsUiaTree.titleOf(window) + " »)");
            }
            int seconds = (int) Math.max(5, Math.min(PER_CONVERSATION_SECONDS, (remainingMs - 8_000L) / 1000));
            ObjectNode params = mapper.createObjectNode();
            params.put("maxSteps", TeamsUiaHistory.MAX_STEPS);
            params.put("maxSeconds", seconds);
            params.put("maxMessages", PER_CONVERSATION_MAX);
            params.put("floorDays", FLOOR_DAYS);
            params.put("floorAlways", true);
            params.set("knownIds", TeamsUiaHistory.params(TeamsUiaHistory.LAST_READ, knownIds, mapper)
                    .path("knownIds"));
            JsonNode raw = scripts.run(HISTORY_SCRIPT, params, (seconds + 40) * 1000L);
            ObjectNode conversation = TeamsUiaHistory.structure(raw, TeamsUiaHistory.LAST_READ, mapper,
                    LocalDate.now());
            ArrayNode messages = (ArrayNode) conversation.path("messages");
            while (messages.size() > PER_CONVERSATION_MAX) {
                messages.remove(0);
            }
            group.put("ok", true);
            group.put("title", conversation.path("title").asText(entry.label()));
            group.put("windowTitle", window);
            group.set("messages", messages);
            group.set("history", conversation.path("history"));
            return group;
        } catch (TeamsUiaTree.NoConversationException e) {
            return failed(group, "aucun message lisible dans cette conversation");
        } catch (ScriptFailure e) {
            return failed(group, e.getMessage());
        } catch (RuntimeException e) {
            return failed(group, "lecture interrompue (" + e.getClass().getSimpleName() + ")");
        }
    }

    private JsonNode select(Entry entry) throws ScriptFailure {
        ObjectNode params = mapper.createObjectNode();
        params.put("aid", entry.aid());
        params.put("label", entry.label());
        return scripts.run(SELECT_SCRIPT, params, SELECT_TIMEOUT_MS);
    }

    /** Revient à l'origine ; vrai si la fenêtre montre de nouveau la conversation d'avant (titre court identique, 2 essais). */
    private boolean back(Entry origin, String originWindow) {
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                JsonNode selected = select(origin);
                // Titre court (F-283) : un compteur ou un suffixe de la fenêtre ne doit pas faire croire à un échec.
                if (TeamsUiaTree.titleOf(originWindow).equals(TeamsUiaTree.titleOf(selected.path("title").asText("")))) {
                    return true;
                }
            } catch (ScriptFailure | RuntimeException e) {
                // second essai
            }
        }
        return false;
    }

    private ObjectNode entryNode(Entry entry) {
        ObjectNode node = mapper.createObjectNode();
        node.put("label", entry.label());
        node.put("type", entry.type());
        node.put("mention", entry.mention());
        return node;
    }

    private static ObjectNode failed(ObjectNode group, String error) {
        group.put("ok", false);
        group.put("error", error);
        return group;
    }
}
