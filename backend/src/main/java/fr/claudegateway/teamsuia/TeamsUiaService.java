package fr.claudegateway.teamsuia;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import fr.claudegateway.runner.RunnerStatusService;
import fr.claudegateway.runner.audit.RunnerAuditService;
import fr.claudegateway.runner.channel.RunnerCallResult;
import fr.claudegateway.runner.channel.RunnerErrorCodes;
import fr.claudegateway.runner.channel.RunnerTarget;
import fr.claudegateway.runner.host.RunnerHost;
import fr.claudegateway.runner.host.RunnerHostService;
import fr.claudegateway.runner.relay.RunnerCallRouter;

/**
 * <b>Lire la conversation Teams ouverte</b> sur un poste, par l'accessibilité Windows (F-283 / SF-283-02).
 *
 * <p>La gateway <b>relaie</b> : le runner relève l'arbre UI Automation et le structure ; ici, on vérifie
 * l'appartenance du poste (seul point : {@link RunnerHostService#requireOwned}), on dit d'avance si la lecture a
 * une chance ({@link #availability}), on appelle, on journalise, et on traduit les refus en phrases lisibles.
 * Lecture seule, à la demande, jamais en arrière-plan. Réutilisé par le bouton « Teams » du sujet
 * (SF-283-03), le raccourci du poste (SF-283-04) et l'outil de l'agent (SF-283-05).</p>
 */
@Service
public class TeamsUiaService {

    private static final Logger log = LoggerFactory.getLogger(TeamsUiaService.class);

    /** Capacité du runner : PowerShell Windows joignable. */
    public static final String CAPABILITY = "teams-uia";
    /** Capacité du runner : il connaît la lecture, mais le poste n'est pas sous Windows. */
    public static final String CAPABILITY_OFF = "teams-uia-off";
    public static final String READ_TOOL = "uia_teams_read";
    public static final String CAPTURE_TOOL = "uia_teams_capture";
    /** Le runner borne PowerShell à 25 s ; un peu plus ici pour recevoir son verdict plutôt qu'un délai nu. */
    public static final long CALL_TIMEOUT_MS = 35_000L;
    /** F-298 : capacité du runner — il sait remonter l'historique de la conversation. */
    public static final String CAPABILITY_HISTORY = "teams-uia-history";
    /** F-298 : le runner borne la remontée à 100 s (60 s de défilement) ; un peu plus ici. */
    public static final long HISTORY_CALL_TIMEOUT_MS = 120_000L;
    /** F-298 : la lecture de l'écran, sans défilement (comportement F-283). */
    public static final String SCOPE_SCREEN = "screen";
    static final String MSG_HISTORY_UPDATE = "Mettez à jour le runner de ce poste pour remonter l'historique :"
            + " seuls les messages chargés à l'écran ont été lus.";

    static final String MSG_OFFLINE = "Poste hors ligne : allumez-le et lancez le runner.";
    static final String MSG_UPDATE = "Mettez à jour le runner de ce poste : il ne sait pas encore lire Teams.";
    static final String MSG_NOT_WINDOWS = "Ce poste n'est pas sous Windows : Teams ne peut pas y être lu.";
    static final String MSG_READY = "Prêt : la lecture se fait à la demande, en lecture seule.";

    /** Ce que l'écran peut dire sans appeler le poste. */
    public enum State {
        READY, OFFLINE, UPDATE_RUNNER, NOT_WINDOWS
    }

    public record Availability(State state, String message) {

        public boolean ready() {
            return state == State.READY;
        }
    }

    /** Résultat du bouton « Tester » : jamais le texte des messages. */
    public record TestResult(boolean readable, String title, int messageCount, long durationMs, String code,
            String message) {
    }

    /** Une capture JPEG de la fenêtre Teams. */
    public record Capture(String mime, int width, int height, byte[] bytes) {
    }

    private final RunnerHostService hostService;
    private final RunnerStatusService statusService;
    private final RunnerCallRouter router;
    private final RunnerAuditService auditService;
    private final ObjectMapper objectMapper;

    public TeamsUiaService(RunnerHostService hostService, RunnerStatusService statusService,
            RunnerCallRouter router, RunnerAuditService auditService, ObjectMapper objectMapper) {
        this.hostService = hostService;
        this.statusService = statusService;
        this.router = router;
        this.auditService = auditService;
        this.objectMapper = objectMapper;
    }

    /**
     * Ce que l'écran peut dire sans appeler le poste.
     *
     * @throws fr.claudegateway.runner.host.RunnerHostNotFoundException poste inconnu ou d'autrui (404)
     */
    public Availability availability(UUID userId, UUID hostId) {
        RunnerHost host = hostService.requireOwned(userId, hostId);
        return availabilityOf(userId, host);
    }

    private Availability availabilityOf(UUID userId, RunnerHost host) {
        Set<String> caps = hostService.declaredCapabilities(host.getId());
        if (caps.contains(CAPABILITY_OFF) && !caps.contains(CAPABILITY)) {
            return new Availability(State.NOT_WINDOWS, MSG_NOT_WINDOWS);
        }
        if (!statusService.statusOf(userId, host).connected()) {
            return new Availability(State.OFFLINE, MSG_OFFLINE);
        }
        if (!caps.contains(CAPABILITY)) {
            return new Availability(State.UPDATE_RUNNER, MSG_UPDATE);
        }
        return new Availability(State.READY, MSG_READY);
    }

    /**
     * Lit la conversation ouverte dans Teams sur ce poste.
     *
     * @param origin libellé inscrit au journal du poste (« test », « sujet », « raccourci », « agent »)
     * @throws TeamsUiaException lecture impossible (poste, runner, Teams), message lisible
     */
    public TeamsUiaConversation read(UUID userId, UUID hostId, String origin) {
        return read(userId, hostId, origin, SCOPE_SCREEN, List.of());
    }

    /**
     * F-298 / SF-298-01 — lit la conversation en <b>remontant l'historique</b> : le runner fait défiler la liste des
     * messages vers le haut par l'accessibilité, relève à chaque pas, puis remet la vue en bas. Portée
     * {@value #SCOPE_SCREEN} (ou runner sans la capacité {@value #CAPABILITY_HISTORY}) : lecture de l'écran, comme
     * F-283 — le second cas le dit dans {@link TeamsUiaConversation.History#notice()}.
     *
     * @param scope    {@code last_read}, {@code today}, {@code last50} ou {@value #SCOPE_SCREEN}
     * @param knownIds identifiants déjà envoyés au sujet (arrêt de {@code last_read}), lus sous {@code user_id}
     */
    public TeamsUiaConversation read(UUID userId, UUID hostId, String origin, String scope, List<String> knownIds) {
        RunnerHost host = hostService.requireOwned(userId, hostId);
        requireReady(userId, host);
        boolean history = scope != null && !SCOPE_SCREEN.equals(scope);
        if (history && !hostService.declaredCapabilities(host.getId()).contains(CAPABILITY_HISTORY)) {
            TeamsUiaConversation screen = parseOrFail(call(userId, host, READ_TOOL, origin,
                    objectMapper.createObjectNode(), CALL_TIMEOUT_MS));
            return new TeamsUiaConversation(screen.title(), screen.windowTitle(), screen.nodes(),
                    screen.durationMs(), screen.messages(),
                    new TeamsUiaConversation.History(scope, 0, "update_runner", false, true, MSG_HISTORY_UPDATE));
        }
        if (!history) {
            return parseOrFail(call(userId, host, READ_TOOL, origin, objectMapper.createObjectNode(),
                    CALL_TIMEOUT_MS));
        }
        com.fasterxml.jackson.databind.node.ObjectNode input = objectMapper.createObjectNode();
        com.fasterxml.jackson.databind.node.ObjectNode request = input.putObject("history");
        request.put("scope", scope);
        com.fasterxml.jackson.databind.node.ArrayNode known = request.putArray("knownIds");
        (knownIds == null ? List.<String>of() : knownIds).forEach(known::add);
        return parseOrFail(call(userId, host, READ_TOOL, (origin == null ? "lecture" : origin) + ", historique",
                input, HISTORY_CALL_TIMEOUT_MS));
    }

    private TeamsUiaConversation parseOrFail(RunnerCallResult result) {
        try {
            return parse(objectMapper.readTree(result.content()));
        } catch (Exception e) {
            throw new TeamsUiaException("uia_failed", "La lecture de Teams a rendu une réponse illisible.");
        }
    }

    /**
     * Capture la fenêtre Teams du poste (images d'un message).
     *
     * @throws TeamsUiaException capture impossible, message lisible
     */
    public Capture capture(UUID userId, UUID hostId, String origin) {
        RunnerHost host = hostService.requireOwned(userId, hostId);
        requireReady(userId, host);
        RunnerCallResult result = call(userId, host, CAPTURE_TOOL, origin, objectMapper.createObjectNode(),
                CALL_TIMEOUT_MS);
        try {
            JsonNode node = objectMapper.readTree(result.content());
            byte[] bytes = Base64.getDecoder().decode(node.path("base64").asText(""));
            if (bytes.length == 0) {
                throw new IllegalArgumentException("vide");
            }
            return new Capture(node.path("mime").asText("image/jpeg"), node.path("width").asInt(),
                    node.path("height").asInt(), bytes);
        } catch (Exception e) {
            throw new TeamsUiaException("uia_failed", "La capture de Teams a rendu une réponse illisible.");
        }
    }

    /** Le bouton « Tester » de la carte du poste : une vraie lecture, dont on ne rend que le verdict. */
    public TestResult test(UUID userId, UUID hostId) {
        RunnerHost host = hostService.requireOwned(userId, hostId);
        try {
            TeamsUiaConversation conversation = read(userId, host.getId(), "test");
            return new TestResult(true, conversation.title(), conversation.messages().size(),
                    conversation.durationMs(), null, "Teams est lisible : « " + conversation.title() + " », "
                            + conversation.messages().size() + " message(s) lu(s).");
        } catch (TeamsUiaException e) {
            return new TestResult(false, null, 0, 0L, e.code(), e.getMessage());
        }
    }

    // ------------------------------------------------------------------ appel

    private void requireReady(UUID userId, RunnerHost host) {
        Availability availability = availabilityOf(userId, host);
        if (!availability.ready()) {
            throw new TeamsUiaException(availability.state().name().toLowerCase(java.util.Locale.ROOT),
                    availability.message());
        }
    }

    private RunnerCallResult call(UUID userId, RunnerHost host, String tool, String origin, JsonNode input,
            long timeoutMs) {
        RunnerTarget target = new RunnerTarget(host.getId(), null, "");
        String callId = UUID.randomUUID().toString();
        RunnerCallResult result = router.call(target, callId, tool, input, timeoutMs);
        try {
            auditService.recordCall(userId, target, callId, tool,
                    "Teams (" + (origin == null || origin.isBlank() ? "lecture" : origin) + ")", result);
        } catch (RuntimeException e) {
            log.warn("Audit d'une lecture Teams non écrit (poste={}, outil={})", host.getId(), tool);
        }
        if (!result.ok()) {
            throw new TeamsUiaException(result.errorCode() == null ? "uia_failed" : result.errorCode(),
                    messageOf(result));
        }
        return result;
    }

    static String messageOf(RunnerCallResult result) {
        String code = result.errorCode() == null ? "" : result.errorCode();
        return switch (code) {
            case RunnerErrorCodes.RUNNER_UNAVAILABLE, RunnerErrorCodes.RUNNER_NOT_ON_THIS_NODE -> MSG_OFFLINE;
            case RunnerErrorCodes.RUNNER_TIMEOUT -> "Teams n'a pas répondu à temps.";
            case RunnerErrorCodes.UNSUPPORTED_TOOL -> result.errorMessage() != null
                    && !result.errorMessage().isBlank() ? result.errorMessage() : MSG_UPDATE;
            default -> result.errorMessage() != null && !result.errorMessage().isBlank()
                    ? result.errorMessage() : "La lecture de Teams a échoué.";
        };
    }

    static TeamsUiaConversation parse(JsonNode node) {
        List<TeamsUiaConversation.Message> messages = new ArrayList<>();
        for (JsonNode m : node.path("messages")) {
            List<String> links = new ArrayList<>();
            m.path("links").forEach(link -> links.add(link.asText()));
            messages.add(new TeamsUiaConversation.Message(m.path("id").asText(""), textOrNull(m.path("author")),
                    m.path("mine").asBoolean(false), textOrNull(m.path("timestamp")),
                    textOrNull(m.path("timestampIso")), m.path("text").asText(""), links,
                    m.path("hasImage").asBoolean(false)));
        }
        JsonNode h = node.path("history");
        TeamsUiaConversation.History history = h.isObject()
                ? new TeamsUiaConversation.History(h.path("scope").asText(""), h.path("steps").asInt(0),
                        h.path("stop").asText(""), h.path("scrolled").asBoolean(false),
                        h.path("restored").asBoolean(true), null)
                : null;
        return new TeamsUiaConversation(node.path("title").asText("Conversation Teams"),
                node.path("windowTitle").asText(""), node.path("nodes").asInt(0), node.path("durationMs").asLong(0),
                messages, history);
    }

    private static String textOrNull(JsonNode node) {
        return node == null || node.isNull() || node.isMissingNode() ? null : node.asText();
    }
}
