package fr.claudegateway.runner.teamsuia;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * <b>Remonter l'historique de la conversation Teams</b> par l'accessibilité Windows (F-298 / SF-298-01).
 *
 * <p>Le script {@code teams-uia-history.ps1} fait défiler la liste des messages vers le haut (ScrollPattern, à défaut
 * ScrollItemPattern), relève à chaque pas le sous-arbre de chaque message nouveau (Teams décharge le bas en remontant),
 * puis remet la vue en bas. Ici, pur et testable : les paramètres de la portée, le transport du script (compressé —
 * la ligne de commande Windows est bornée à 32 767 caractères), et la reconstruction d'un arbre synthétique rangé par
 * identifiant (l'identifiant Teams est l'horodatage d'envoi en ms), passé au parseur de F-283 inchangé.</p>
 */
public final class TeamsUiaHistory {

    /** Les portées que la gateway peut demander ({@code screen} ne passe pas par ici). */
    public static final String LAST_READ = "last_read";
    public static final String TODAY = "today";
    public static final String LAST50 = "last50";

    static final int LAST_READ_MAX = 100;
    static final int LAST_READ_FLOOR_DAYS = 7;
    static final int TODAY_MAX = 200;
    static final int LAST_COUNT = 50;
    static final int MAX_STEPS = 30;
    static final int MAX_SECONDS = 60;
    static final int MAX_KNOWN = 200;
    private static final int MAX_ID_CHARS = 20;

    private TeamsUiaHistory() {
    }

    /** Portée inconnue. */
    public static final class InvalidScopeException extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        InvalidScopeException(String scope) {
            super("Portée inconnue : " + scope);
        }
    }

    /**
     * Les paramètres du script pour une portée.
     *
     * @param scope    {@value #LAST_READ}, {@value #TODAY} ou {@value #LAST50}
     * @param knownIds identifiants déjà envoyés au sujet (seule {@value #LAST_READ} s'en sert)
     */
    static ObjectNode params(String scope, JsonNode knownIds, ObjectMapper mapper) {
        ObjectNode params = mapper.createObjectNode();
        params.put("maxSteps", MAX_STEPS);
        params.put("maxSeconds", MAX_SECONDS);
        ArrayNode known = params.putArray("knownIds");
        switch (normalize(scope)) {
            case LAST_READ -> {
                params.put("maxMessages", LAST_READ_MAX);
                params.put("floorDays", LAST_READ_FLOOR_DAYS);
                if (knownIds != null && knownIds.isArray()) {
                    for (JsonNode id : knownIds) {
                        String text = id.asText("");
                        if (known.size() < MAX_KNOWN && !text.isEmpty() && text.length() <= MAX_ID_CHARS
                                && text.chars().allMatch(Character::isDigit)) {
                            known.add(text);
                        }
                    }
                }
            }
            case TODAY -> {
                params.put("maxMessages", TODAY_MAX);
                params.put("today", true);
            }
            case LAST50 -> params.put("maxMessages", LAST_COUNT);
            default -> throw new InvalidScopeException(scope);
        }
        return params;
    }

    static String normalize(String scope) {
        return scope == null || scope.isBlank() ? LAST_READ : scope.strip().toLowerCase(Locale.ROOT);
    }

    /**
     * Le source PowerShell réellement lancé : un amorçage qui décompresse le script (paramètres posés en tête) et
     * l'exécute. Le script fait ≈ 12 Ko, la ligne {@code -EncodedCommand} en UTF-16 + base64 le triplerait.
     */
    static String bootstrap(String script, ObjectNode params, ObjectMapper mapper) throws IOException {
        String encodedParams = Base64.getEncoder()
                .encodeToString(mapper.writeValueAsString(params).getBytes(StandardCharsets.UTF_8));
        String full = "$CgParams = '" + encodedParams + "'\n" + script;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(bytes)) {
            gzip.write(full.getBytes(StandardCharsets.UTF_8));
        }
        String payload = Base64.getEncoder().encodeToString(bytes.toByteArray());
        return "$ErrorActionPreference = 'Stop'\n"
                + "$cgZip = New-Object IO.Compression.GZipStream((New-Object IO.MemoryStream(,"
                + "[Convert]::FromBase64String('" + payload + "'))), [IO.Compression.CompressionMode]::Decompress)\n"
                + "$cgSource = (New-Object IO.StreamReader($cgZip, [Text.Encoding]::UTF8)).ReadToEnd()\n"
                + "Invoke-Expression $cgSource\n";
    }

    /**
     * Range les fragments relevés, structure la conversation (parseur F-283) et la borne selon la portée.
     *
     * @param raw   sortie décodée du script : {@code {window, process, ms, chunks:[{id, nodes}], history:{…}}}
     * @param scope portée demandée
     * @param today date du poste
     */
    static ObjectNode structure(JsonNode raw, String scope, ObjectMapper mapper, LocalDate today) {
        Map<String, JsonNode> byId = new LinkedHashMap<>();
        for (JsonNode chunk : raw.path("chunks")) {
            String id = chunk.path("id").asText("");
            JsonNode nodes = chunk.path("nodes");
            if (id.isEmpty() || !nodes.isArray() || nodes.isEmpty()) {
                continue;
            }
            JsonNode previous = byId.get(id);
            if (previous == null || nodes.size() > previous.size()) {
                byId.put(id, nodes);
            }
        }
        List<String> ids = new ArrayList<>(byId.keySet());
        ids.sort(Comparator.comparingLong(TeamsUiaHistory::orderOf));

        ObjectNode synthetic = mapper.createObjectNode();
        String window = raw.path("window").asText("");
        synthetic.put("window", window);
        synthetic.put("process", raw.path("process").asText(""));
        synthetic.put("ms", raw.path("ms").asLong(0));
        ArrayNode nodes = synthetic.putArray("nodes");
        nodes.addObject().put("d", 0).put("t", "Window").put("n", window).put("i", "").put("c", "TeamsWebView");
        nodes.addObject().put("d", 1).put("t", "Group").put("n", "").put("i", "chat-pane-list").put("c", "fui-Chat");
        for (String id : ids) {
            for (JsonNode node : byId.get(id)) {
                ObjectNode copy = node.deepCopy();
                copy.put("d", node.path("d").asInt(0) + 2);
                nodes.add(copy);
            }
        }
        ObjectNode out = TeamsUiaTree.structure(synthetic, mapper, today);
        JsonNode history = raw.path("history");
        bound((ArrayNode) out.path("messages"), normalize(scope), history.path("floor").asLong(0));
        ObjectNode trace = out.putObject("history");
        trace.put("scope", normalize(scope));
        trace.put("steps", history.path("steps").asInt(0));
        trace.put("stop", history.path("stop").asText("max"));
        trace.put("scrolled", history.path("scrolled").asBoolean(false));
        trace.put("restored", history.path("restored").asBoolean(true));
        trace.put("method", history.path("method").asText(""));
        trace.put("durationMs", history.path("ms").asLong(raw.path("ms").asLong(0)));
        if (history.hasNonNull("error")) {
            trace.put("error", history.path("error").asText());
        }
        out.put("nodes", nodes.size());
        return out;
    }

    /** {@value #TODAY} : depuis le plancher (minuit du poste) ; {@value #LAST50} : les 50 plus récents. */
    static void bound(ArrayNode messages, String scope, long floor) {
        if (TODAY.equals(scope) && floor > 0) {
            for (int k = messages.size() - 1; k >= 0; k--) {
                long id = orderOf(messages.get(k).path("id").asText(""));
                if (id != Long.MAX_VALUE && id < floor) {
                    messages.remove(k);
                }
            }
        } else if (LAST50.equals(scope)) {
            while (messages.size() > LAST_COUNT) {
                messages.remove(0);
            }
        }
    }

    /** L'identifiant Teams est l'horodatage d'envoi en ms ; un identifiant non numérique va en dernier. */
    static long orderOf(String id) {
        try {
            return Long.parseLong(id);
        } catch (NumberFormatException e) {
            return Long.MAX_VALUE;
        }
    }
}
