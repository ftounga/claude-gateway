package fr.claudegateway.runner.teamsuia;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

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
 */
public final class TeamsUiaDeposit {

    static final String DEPOSIT_SCRIPT = "teams-uia-deposit.ps1";
    static final long DEPOSIT_TIMEOUT_MS = 45_000L;
    static final int MAX_CANDIDATES = 10;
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
        TeamsUiaUnread.Entry target;
        if (!aid.isEmpty() && !label.isEmpty()) {
            target = new TeamsUiaUnread.Entry(label, aid, label, "", false, false);
        } else {
            if (recipient.isEmpty()) {
                throw new TeamsUiaUnread.Refused("invalid_input", "Destinataire manquant.");
            }
            List<TeamsUiaUnread.Entry> found = candidates(recipient);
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
        ObjectNode params = mapper.createObjectNode();
        params.put("label", target.label());
        params.put("text", text);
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
        out.put("conversation", target.label());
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

    static List<TeamsUiaUnread.Entry> match(List<TeamsUiaUnread.Entry> conversations, String recipient) {
        List<String> words = java.util.Arrays.stream(normalize(recipient).split(" "))
                .filter(word -> word.length() >= 2).toList();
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
