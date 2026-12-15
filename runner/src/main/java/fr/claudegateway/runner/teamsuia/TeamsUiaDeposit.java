package fr.claudegateway.runner.teamsuia;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * <b>Déposer un brouillon dans Teams</b> (F-303 / SF-303-01) — jamais l'envoyer.
 *
 * <p>Entrée {@code {recipient, aid?, label?, text, mentions:[{name, query}]}}. Sans {@code aid}, la conversation du
 * destinataire est cherchée dans la liste ({@code teams-uia-list.ps1}, lecture seule) : retenues = celles dont le
 * libellé contient tous les mots du nom (accents et casse ignorés). <b>Une seule</b> ⇒ ouverte ; zéro ou plusieurs ⇒
 * {@code {status:"choose", candidates}} et <b>rien ne bouge dans Teams</b> (jamais deviner). Avec {@code aid} (choix de
 * l'utilisateur) ou une seule candidate : ouverture ({@code teams-uia-select.ps1}), vérifiée par le titre, puis dépôt
 * ({@code teams-uia-deposit.ps1}). Teams <b>reste</b> sur la conversation : c'est là que l'utilisateur relit et
 * appuie lui-même sur Entrée.</p>
 *
 * <p><b>SF-303-03 — l'annuaire.</b> Aucune conversation de la liste ne correspond et le destinataire ressemble à une
 * personne ({@link #looksLikePerson}) : le parcours natif « Nouveau message » de Teams ({@code teams-uia-directory.ps1})
 * cherche la personne dans l'annuaire. Une seule personne porte tous les mots ⇒ choisie puis vérifiée (bascule sur son
 * tête-à-tête, ou pastille unique « À : » si aucune conversation n'existe) ; plusieurs ⇒ {@code choose} (aid
 * {@value #DIRECTORY_PREFIX}…, rien n'est déposé) ; aucune ⇒ refus {@code not_in_directory}. Le parcours qui
 * abandonne revient sur la conversation d'origine, ce qui referme le « Nouveau message » vide.</p>
 */
public final class TeamsUiaDeposit {

    static final String DEPOSIT_SCRIPT = "teams-uia-deposit.ps1";
    static final String DIRECTORY_SCRIPT = "teams-uia-directory.ps1";
    static final long DIRECTORY_TIMEOUT_MS = 40_000L;
    /** Préfixe de l'{@code aid} d'une personne de l'annuaire proposée au choix (suivi du nom exact de l'option). */
    static final String DIRECTORY_PREFIX = "annuaire:";
    /** Mots qui désignent un groupe, une équipe ou un canal, jamais une personne. */
    private static final Set<String> GROUP_WORDS = Set.of("equipe", "equipes", "team", "teams", "groupe", "group",
            "canal", "channel", "projet", "project", "comite", "support", "service", "direction", "pole", "cellule",
            "tous", "all", "general", "reunion", "squad", "guilde", "chapter");
    static final long DEPOSIT_TIMEOUT_MS = 45_000L;
    static final int MAX_CANDIDATES = 10;
    static final int MAX_LABEL = 160;
    static final int MAX_MENTIONS = 3;
    static final int MAX_TEXT = 8_000;

    private final TeamsUiaUnread.Scripts scripts;
    private final ObjectMapper mapper;

    TeamsUiaDeposit(TeamsUiaUnread.Scripts scripts, ObjectMapper mapper) {
        this.scripts = scripts;
        this.mapper = mapper;
    }

    /**
     * @throws TeamsUiaUnread.Refused      entrée invalide (rien n'a bougé)
     * @throws TeamsUiaUnread.ScriptFailure lecture, ouverture ou dépôt impossible
     */
    ObjectNode deposit(JsonNode request) throws TeamsUiaUnread.Refused, TeamsUiaUnread.ScriptFailure {
        String recipient = request.path("recipient").asText("").strip();
        String text = request.path("text").asText("");
        if (text.isBlank()) {
            throw new TeamsUiaUnread.Refused("invalid_input", "Rien à déposer : le message est vide.");
        }
        if (text.length() > MAX_TEXT) {
            throw new TeamsUiaUnread.Refused("invalid_input", "Message trop long pour être déposé (8 000 caractères).");
        }
        String aid = request.path("aid").asText("").strip();
        String label = request.path("label").asText("").strip();
        if (aid.startsWith(DIRECTORY_PREFIX)) {
            String option = aid.substring(DIRECTORY_PREFIX.length()).strip();
            if (recipient.isEmpty() || option.isEmpty()) {
                throw new TeamsUiaUnread.Refused("invalid_input", "Destinataire manquant.");
            }
            return fromDirectory(recipient, option, request, text);
        }
        TeamsUiaUnread.Entry target;
        if (!aid.isEmpty() && !label.isEmpty()) {
            target = new TeamsUiaUnread.Entry(label, aid, label, "", false, false);
        } else {
            if (recipient.isEmpty()) {
                throw new TeamsUiaUnread.Refused("invalid_input", "Destinataire manquant.");
            }
            List<TeamsUiaUnread.Entry> found = candidates(recipient);
            if (found.isEmpty() && looksLikePerson(recipient)) {
                return fromDirectory(recipient, null, request, text);
            }
            if (found.size() != 1) {
                return choose(found);
            }
            target = found.get(0);
        }
        JsonNode selected = select(target);
        String window = selected.path("title").asText("");
        if (!TeamsUiaUnread.matches(target.name(), TeamsUiaTree.titleOf(window))
                && !normalize(window).contains(normalize(target.label()))) {
            throw new TeamsUiaUnread.ScriptFailure("title_mismatch", "La conversation « " + target.label()
                    + " » ne s'est pas ouverte (fenêtre : « " + TeamsUiaTree.titleOf(window) + " »). Rien n'a été déposé.");
        }
        return depositInto(target.label(), window, false, request, text);
    }

    /**
     * SF-303-03 — la personne par l'annuaire Teams ({@code option} : le nom exact choisi par l'utilisateur, sinon
     * {@code null}), puis le dépôt. Plusieurs personnes ⇒ {@code choose} ; aucune ⇒ refus.
     */
    private ObjectNode fromDirectory(String recipient, String option, JsonNode request, String text)
            throws TeamsUiaUnread.Refused, TeamsUiaUnread.ScriptFailure {
        List<String> words = wordsOf(recipient);
        if (words.isEmpty()) {
            throw new TeamsUiaUnread.Refused("invalid_input", "Destinataire manquant.");
        }
        ObjectNode params = mapper.createObjectNode();
        params.put("query", recipient);
        ArrayNode w = params.putArray("words");
        words.forEach(w::add);
        if (option != null) {
            params.put("option", option);
        }
        JsonNode raw = scripts.run(DIRECTORY_SCRIPT, params, DIRECTORY_TIMEOUT_MS);
        String status = raw.path("status").asText("");
        if ("choose".equals(status)) {
            ObjectNode out = mapper.createObjectNode();
            out.put("status", "choose");
            out.put("source", "directory");
            ArrayNode candidates = out.putArray("candidates");
            for (JsonNode o : raw.path("options")) {
                String name = o.path("name").asText("").strip();
                if (name.isEmpty() || candidates.size() >= MAX_CANDIDATES) {
                    continue;
                }
                ObjectNode c = candidates.addObject();
                c.put("label", name.length() > MAX_LABEL ? name.substring(0, MAX_LABEL - 1) + "…" : name);
                c.put("type", "annuaire");
                c.put("aid", DIRECTORY_PREFIX + name);
            }
            out.put("total", raw.path("total").asInt(candidates.size()));
            return out;
        }
        if (!"opened".equals(status)) {
            throw new TeamsUiaUnread.Refused("not_in_directory", "« " + recipient + " » est introuvable dans"
                    + " l'annuaire Teams : vérifiez le nom, ou copiez le message.");
        }
        String display = raw.path("display").asText("").strip();
        boolean newChat = "new".equals(raw.path("mode").asText(""));
        String window = raw.path("title").asText("");
        // Défense : la personne ouverte porte tous les mots du destinataire, et l'écran la montre bien.
        String shown = newChat ? raw.path("tag").asText("") : window;
        if (display.isEmpty() || !hasAllWords(display, words) || !normalize(shown).contains(normalize(display))) {
            throw new TeamsUiaUnread.ScriptFailure("title_mismatch", "La conversation de « " + recipient
                    + " » ne s'est pas ouverte (fenêtre : « " + TeamsUiaTree.titleOf(window) + " »). Rien n'a été déposé.");
        }
        return depositInto(display, window, newChat, request, text);
    }

    /** Le dépôt dans la conversation ouverte et vérifiée ({@code newChat} : vérifiée par la pastille « À : »). */
    private ObjectNode depositInto(String label, String window, boolean newChat, JsonNode request, String text)
            throws TeamsUiaUnread.ScriptFailure {
        ObjectNode params = mapper.createObjectNode();
        params.put("label", label);
        params.put("text", text);
        if (newChat) {
            params.put("newChat", true);
        }
        ArrayNode mentions = params.putArray("mentions");
        int n = 0;
        for (JsonNode m : request.path("mentions")) {
            String name = m.path("name").asText("").strip();
            if (name.isEmpty() || n >= MAX_MENTIONS) {
                continue;
            }
            ObjectNode mention = mentions.addObject();
            mention.put("name", name);
            String query = m.path("query").asText("").strip();
            mention.put("query", query.isEmpty() ? queryOf(name) : query);
            n++;
        }
        JsonNode raw = scripts.run(DEPOSIT_SCRIPT, params, DEPOSIT_TIMEOUT_MS);
        ObjectNode out = mapper.createObjectNode();
        out.put("status", "deposited");
        out.put("conversation", label);
        out.put("title", TeamsUiaTree.titleOf(raw.path("title").asText(window)));
        out.put("deposited", raw.path("deposited").asBoolean(false));
        out.set("mentions", raw.path("mentions").isArray() ? raw.path("mentions") : mapper.createArrayNode());
        out.put("durationMs", raw.path("ms").asLong(0));
        return out;
    }

    /** Les conversations dont le libellé contient tous les mots du nom ; les tête-à-tête d'abord. */
    List<TeamsUiaUnread.Entry> candidates(String recipient) throws TeamsUiaUnread.ScriptFailure {
        JsonNode raw = scripts.run(TeamsUiaUnread.LIST_SCRIPT, mapper.createObjectNode(), TeamsUiaUnread.LIST_TIMEOUT_MS);
        List<TeamsUiaUnread.Item> items = new ArrayList<>();
        for (JsonNode node : raw.path("items")) {
            items.add(new TeamsUiaUnread.Item(node.path("n").asText(""), node.path("a").asText(""),
                    node.path("d").asInt(0), node.path("o").asBoolean(false)));
        }
        return match(TeamsUiaUnread.classify(raw.path("window").asText(""), items).conversations(), recipient);
    }

    /** Les mots du nom, normalisés, d'au moins deux lettres. */
    static List<String> wordsOf(String recipient) {
        return java.util.Arrays.stream(normalize(recipient).split(" ")).filter(word -> word.length() >= 2).toList();
    }

    static boolean hasAllWords(String label, List<String> words) {
        return !words.isEmpty() && java.util.Arrays.asList(normalize(label).split(" ")).containsAll(words);
    }

    /**
     * Vrai si le destinataire ressemble à une personne (« Prénom Nom ») : 2 à 4 mots faits de lettres (trait d'union,
     * apostrophe et point admis), aucun chiffre, aucun mot de groupe (équipe, canal, projet…). Seule une personne passe
     * par l'annuaire ; un groupe ou un canal introuvable garde le choix (ou le refus) de la liste.
     */
    static boolean looksLikePerson(String recipient) {
        String[] parts = recipient == null ? new String[0] : recipient.strip().split("\\s+");
        if (parts.length < 2 || parts.length > 4) {
            return false;
        }
        for (String part : parts) {
            if (!part.matches("\\p{L}[\\p{L}'’.-]*")) {
                return false;
            }
        }
        return wordsOf(recipient).stream().noneMatch(GROUP_WORDS::contains);
    }

    static List<TeamsUiaUnread.Entry> match(List<TeamsUiaUnread.Entry> conversations, String recipient) {
        List<String> words = wordsOf(recipient);
        List<TeamsUiaUnread.Entry> persons = new ArrayList<>();
        List<TeamsUiaUnread.Entry> others = new ArrayList<>();
        if (words.isEmpty()) {
            return persons;
        }
        for (TeamsUiaUnread.Entry entry : conversations) {
            String label = " " + normalize(entry.label()) + " ";
            if (words.stream().allMatch(word -> label.contains(" " + word + " "))) {
                ("person".equals(entry.type()) ? persons : others).add(entry);
            }
        }
        // Une seule conversation en tête-à-tête avec la personne suffit ; sinon, tout ce qui correspond est proposé.
        if (persons.size() == 1) {
            return persons;
        }
        List<TeamsUiaUnread.Entry> all = new ArrayList<>(persons);
        all.addAll(others);
        return all;
    }

    private ObjectNode choose(List<TeamsUiaUnread.Entry> found) {
        ObjectNode out = mapper.createObjectNode();
        out.put("status", "choose");
        ArrayNode candidates = out.putArray("candidates");
        for (TeamsUiaUnread.Entry entry : found.subList(0, Math.min(MAX_CANDIDATES, found.size()))) {
            ObjectNode c = candidates.addObject();
            c.put("label", entry.label());
            c.put("type", entry.type());
            c.put("aid", entry.aid());
        }
        out.put("total", found.size());
        return out;
    }

    private JsonNode select(TeamsUiaUnread.Entry entry) throws TeamsUiaUnread.ScriptFailure {
        ObjectNode params = mapper.createObjectNode();
        params.put("aid", entry.aid());
        params.put("label", entry.label());
        return scripts.run(TeamsUiaUnread.SELECT_SCRIPT, params, TeamsUiaUnread.SELECT_TIMEOUT_MS);
    }

    /** Ce que l'on tape après « @ » : le premier mot du nom (Teams filtre sur le prénom ou le nom). */
    static String queryOf(String name) {
        for (String word : name.strip().split("\\s+")) {
            if (word.length() >= 2) {
                return word;
            }
        }
        return name.strip();
    }

    static String normalize(String text) {
        if (text == null) {
            return "";
        }
        String t = Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        return t.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
    }
}
