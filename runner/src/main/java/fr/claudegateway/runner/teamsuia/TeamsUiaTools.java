package fr.claudegateway.runner.teamsuia;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import fr.claudegateway.runner.ToolContext;
import fr.claudegateway.runner.ToolOutcome;
import fr.claudegateway.runner.teams.ProcessRunner;

/**
 * <b>Lire la conversation Teams ouverte</b> par l'accessibilité Windows (F-283 / SF-283-02) — sans Chrome en
 * débogage, sans réseau, sans droits Microsoft 365.
 *
 * <p>Deux outils, tous deux <b>en lecture seule</b> et lancés <b>à la demande</b> (jamais en arrière-plan) :</p>
 * <ul>
 *   <li>{@value #READ} — relève l'arbre UI Automation de la fenêtre Teams (script PowerShell embarqué) et le
 *       structure en messages ({@link TeamsUiaTree}) ;</li>
 *   <li>{@value #CAPTURE} — une image JPEG de la fenêtre Teams, pour les images d'un message que l'accessibilité
 *       ne décrit pas.</li>
 * </ul>
 *
 * <p>Capacité {@value #CAPABILITY} annoncée quand un Windows PowerShell est joignable (Windows, ou WSL sur
 * Windows) ; sinon {@value #CAPABILITY_OFF} — la gateway distingue ainsi « poste non Windows » de « runner
 * ancien » (aucune des deux annonces).</p>
 */
public final class TeamsUiaTools {

    public static final String CAPABILITY = "teams-uia";
    public static final String CAPABILITY_OFF = "teams-uia-off";
    public static final String READ = "uia_teams_read";
    public static final String CAPTURE = "uia_teams_capture";
    /** F-283 / SF-283-04 : appliquer le réglage du raccourci clavier ({@code enabled}, {@code combo}). */
    public static final String HOTKEY = "uia_teams_hotkey";
    /** Capacité annoncée avec {@link #CAPABILITY} : ce runner sait écouter le raccourci. */
    public static final String CAPABILITY_HOTKEY = "teams-uia-hotkey";
    /** F-298 / SF-298-01 : ce runner sait remonter l'historique ({@code uia_teams_read} avec {@code history}). */
    public static final String CAPABILITY_HISTORY = "teams-uia-history";
    /**
     * F-299 / SF-299-01 : ce runner sait relever les conversations non lues ({@code uia_teams_read} avec
     * {@code unread}).
     */
    public static final String CAPABILITY_UNREAD = "teams-uia-unread";
    /**
     * F-303 / SF-303-01 : déposer un brouillon dans une conversation (collage simulé, mentions), <b>jamais
     * l'envoyer</b>.
     */
    public static final String DEPOSIT = "uia_teams_deposit";
    /** F-303 / SF-303-01 : ce runner sait déposer un brouillon ({@value #DEPOSIT}). */
    public static final String CAPABILITY_DEPOSIT = "teams-uia-deposit";

    /** Délai laissé à PowerShell (démarrage ~1 s + lecture ~2 s mesurés) ; la gateway attend un peu plus. */
    static final long PROCESS_TIMEOUT_MS = 25_000L;
    /**
     * F-298 : remonter l'historique — 60 s de défilement au plus (le script s'arrête de lui-même), + lecture,
     * retour en bas et démarrage de PowerShell.
     */
    static final long HISTORY_TIMEOUT_MS = 100_000L;
    /** Une lecture à la fois sur le poste : une seconde attend la première au plus ce délai. */
    static final long LOCK_WAIT_MS = 30_000L;
    private static final int MAX_ERROR_CHARS = 400;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String powershell;
    private final ProcessRunner processes;
    private final ReentrantLock lock = new ReentrantLock();
    private volatile TeamsHotkey hotkey;

    /**
     * @param powershell chemin du Windows PowerShell, ou {@code null} : poste non Windows
     * @param processes  lanceur de processus (simulé dans les tests)
     */
    public TeamsUiaTools(String powershell, ProcessRunner processes) {
        this.powershell = powershell;
        this.processes = processes;
    }

    /** Les outils de ce poste, PowerShell localisé une fois. */
    public static TeamsUiaTools detect() {
        return new TeamsUiaTools(WindowsPowerShell.locate().orElse(null), ProcessRunner.real());
    }

    public static boolean handles(String tool) {
        return READ.equals(tool) || CAPTURE.equals(tool) || HOTKEY.equals(tool) || DEPOSIT.equals(tool);
    }

    /** Le raccourci clavier du poste (F-283 / SF-283-04), partagé par les deux transports ; {@code null} hors Windows. */
    public TeamsUiaTools withHotkey(TeamsHotkey hotkey) {
        this.hotkey = hotkey;
        return this;
    }

    public TeamsHotkey hotkey() {
        return hotkey;
    }

    /** Vrai si ce poste peut lire Teams (Windows PowerShell joignable). */
    public boolean available() {
        return powershell != null;
    }

    /** L'annonce de la trame {@code ready}. */
    public String capability() {
        return available() ? CAPABILITY : CAPABILITY_OFF;
    }

    /** Toutes les annonces : la lecture, et le raccourci quand il est monté. */
    public java.util.List<String> capabilities() {
        if (!available()) {
            return java.util.List.of(capability());
        }
        return hotkey != null
                ? java.util.List.of(CAPABILITY, CAPABILITY_HISTORY, CAPABILITY_UNREAD, CAPABILITY_DEPOSIT,
                        CAPABILITY_HOTKEY)
                : java.util.List.of(CAPABILITY, CAPABILITY_HISTORY, CAPABILITY_UNREAD, CAPABILITY_DEPOSIT);
    }

    public ToolOutcome execute(String tool, JsonNode input, ToolContext context) {
        if (!available()) {
            return ToolOutcome.error("unsupported_tool",
                    "Ce poste n'est pas sous Windows : Teams ne peut pas y être lu.");
        }
        if (HOTKEY.equals(tool)) {
            return applyHotkey(input);
        }
        JsonNode unread = input == null ? null : input.get("unread");
        // F-303 : le dépôt d'un brouillon ne fait pas la queue non plus (il prend le clavier) : une seule opération.
        boolean sweep = DEPOSIT.equals(tool) || READ.equals(tool) && unread != null && unread.isObject()
                && "sweep".equals(unread.path("mode").asText(""));
        boolean locked;
        try {
            // F-299 : le relevé des non lues ne fait pas la queue (il dure jusqu'à 3 min) : une seule exécution.
            locked = sweep ? lock.tryLock() : lock.tryLock(LOCK_WAIT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ToolOutcome.error("timeout", "Lecture de Teams interrompue.");
        }
        if (!locked) {
            return sweep ? ToolOutcome.error("busy", "Une lecture ou un relevé de Teams est déjà en cours sur ce poste.")
                    : ToolOutcome.error("timeout", "Une autre lecture de Teams est en cours sur ce poste.");
        }
        try {
            if (CAPTURE.equals(tool)) {
                return capture();
            }
            if (DEPOSIT.equals(tool)) {
                return deposit(input);
            }
            if (unread != null && unread.isObject()) {
                return readUnread(unread, sweep);
            }
            JsonNode history = input == null ? null : input.get("history");
            return history != null && history.isObject() ? readHistory(history) : read();
        } finally {
            lock.unlock();
        }
    }

    private ToolOutcome applyHotkey(JsonNode input) {
        if (hotkey == null) {
            return ToolOutcome.error("unsupported_tool", "Le raccourci clavier n'est pas monté sur ce runner.");
        }
        boolean enabled = input != null && input.path("enabled").asBoolean(false);
        String combo = input == null ? null : input.path("combo").asText(null);
        String error = hotkey.apply(enabled, combo);
        if (error != null) {
            return ToolOutcome.error("invalid_input", error);
        }
        String state = "{\"state\":" + quote(hotkey.state()) + "}";
        return ToolOutcome.ok(state, false, state.length());
    }

    private static String quote(String text) {
        try {
            return MAPPER.writeValueAsString(text);
        } catch (IOException e) {
            return "\"\"";
        }
    }

    // ------------------------------------------------------------------ lecture

    private ToolOutcome read() {
        Run run = run("teams-uia-read.ps1");
        if (run.outcome != null) {
            return run.outcome;
        }
        String encoded = run.payload("CGUIA:");
        if (encoded == null) {
            return failed(run.result);
        }
        try {
            JsonNode raw = MAPPER.readTree(Base64.getDecoder().decode(encoded.strip()));
            ObjectNode conversation = TeamsUiaTree.structure(raw, MAPPER);
            String json = MAPPER.writeValueAsString(conversation);
            return ToolOutcome.ok(json, false, json.length());
        } catch (TeamsUiaTree.NoConversationException e) {
            return ToolOutcome.error("no_conversation",
                    "Aucune conversation ouverte dans Teams : ouvrez-la, messages visibles à l'écran.");
        } catch (IOException | IllegalArgumentException e) {
            return ToolOutcome.error("uia_failed", "La lecture de Teams a rendu une sortie illisible.");
        }
    }

    // ------------------------------------------------------------------ historique (F-298)

    /**
     * Remonte la conversation ({@code teams-uia-history.ps1}) : défilement vers le haut, relevé à chaque pas, vue
     * remise en bas. Entrée {@code {scope, knownIds}}.
     */
    private ToolOutcome readHistory(JsonNode history) {
        String scope = history.path("scope").asText(TeamsUiaHistory.LAST_READ);
        String source;
        try {
            ObjectNode params = TeamsUiaHistory.params(scope, history.get("knownIds"), MAPPER);
            source = TeamsUiaHistory.bootstrap(script("teams-uia-history.ps1"), params, MAPPER);
        } catch (TeamsUiaHistory.InvalidScopeException e) {
            return ToolOutcome.error("invalid_input", e.getMessage());
        } catch (IOException e) {
            return ToolOutcome.error("uia_failed", "Script de lecture introuvable dans ce runner.");
        }
        Run run = runSource(source, HISTORY_TIMEOUT_MS);
        if (run.outcome != null) {
            return run.outcome;
        }
        String encoded = run.payload("CGUIA:");
        if (encoded == null) {
            return failed(run.result);
        }
        try {
            JsonNode raw = MAPPER.readTree(Base64.getDecoder().decode(encoded.strip()));
            ObjectNode conversation = TeamsUiaHistory.structure(raw, scope, MAPPER, java.time.LocalDate.now());
            String json = MAPPER.writeValueAsString(conversation);
            return ToolOutcome.ok(json, false, json.length());
        } catch (TeamsUiaTree.NoConversationException e) {
            return ToolOutcome.error("no_conversation",
                    "Aucune conversation ouverte dans Teams : ouvrez-la, messages visibles à l'écran.");
        } catch (IOException | IllegalArgumentException e) {
            return ToolOutcome.error("uia_failed", "La lecture de Teams a rendu une sortie illisible.");
        }
    }

    // ------------------------------------------------------------------ non lues (F-299)

    /** {@code {mode:"list"}} : la liste, sans rien ouvrir ; {@code {mode:"sweep", knownIds}} : le relevé. */
    private ToolOutcome readUnread(JsonNode request, boolean sweep) {
        TeamsUiaUnread unread = new TeamsUiaUnread(this::runScript, MAPPER, System::currentTimeMillis);
        try {
            ObjectNode out = sweep ? unread.sweep(request.get("knownIds")) : unread.list();
            String json = MAPPER.writeValueAsString(out);
            return ToolOutcome.ok(json, false, json.length());
        } catch (TeamsUiaUnread.Refused e) {
            return ToolOutcome.error(e.code(), e.getMessage());
        } catch (TeamsUiaUnread.ScriptFailure e) {
            return ToolOutcome.error(e.code(), e.getMessage());
        } catch (IOException e) {
            return ToolOutcome.error("uia_failed", "Le relevé de Teams a rendu une sortie illisible.");
        }
    }

    // ------------------------------------------------------------------ dépôt d'un brouillon (F-303)

    /** {@code {recipient, aid?, label?, text, mentions}} : ouvrir la conversation, déposer, ne jamais envoyer. */
    private ToolOutcome deposit(JsonNode request) {
        if (request == null || !request.isObject()) {
            return ToolOutcome.error("invalid_input", "Dépôt Teams : entrée manquante.");
        }
        TeamsUiaDeposit deposit = new TeamsUiaDeposit(this::runScript, MAPPER);
        try {
            String json = MAPPER.writeValueAsString(deposit.deposit(request));
            return ToolOutcome.ok(json, false, json.length());
        } catch (TeamsUiaUnread.Refused e) {
            return ToolOutcome.error(e.code(), e.getMessage());
        } catch (TeamsUiaUnread.ScriptFailure e) {
            return ToolOutcome.error(e.code(), e.getMessage());
        } catch (IOException e) {
            return ToolOutcome.error("uia_failed", "Le dépôt dans Teams a rendu une sortie illisible.");
        }
    }

    /** Lance un script (paramètres en tête, transport compressé) et rend le JSON de sa ligne {@code CGUIA:}. */
    JsonNode runScript(String name, ObjectNode params, long timeoutMs) throws TeamsUiaUnread.ScriptFailure {
        String source;
        try {
            source = TeamsUiaHistory.bootstrap(script(name), params, MAPPER);
        } catch (IOException e) {
            throw new TeamsUiaUnread.ScriptFailure("uia_failed", "Script de lecture introuvable dans ce runner.");
        }
        Run run = runSource(source, timeoutMs);
        if (run.outcome != null) {
            throw new TeamsUiaUnread.ScriptFailure(run.outcome.errorCode(), run.outcome.errorMessage());
        }
        String encoded = run.payload("CGUIA:");
        if (encoded == null) {
            ToolOutcome failed = failed(run.result);
            throw new TeamsUiaUnread.ScriptFailure(failed.errorCode(), failed.errorMessage());
        }
        try {
            return MAPPER.readTree(Base64.getDecoder().decode(encoded.strip()));
        } catch (IOException | IllegalArgumentException e) {
            throw new TeamsUiaUnread.ScriptFailure("uia_failed", "La lecture de Teams a rendu une sortie illisible.");
        }
    }

    // ------------------------------------------------------------------ capture

    private ToolOutcome capture() {
        Run run = run("teams-uia-capture.ps1");
        if (run.outcome != null) {
            return run.outcome;
        }
        String line = run.payload("CGIMG:");
        if (line == null) {
            return failed(run.result);
        }
        String[] parts = line.split(":", 3);
        if (parts.length != 3) {
            return ToolOutcome.error("uia_failed", "La capture de Teams a rendu une sortie illisible.");
        }
        try {
            int width = Integer.parseInt(parts[0].strip());
            int height = Integer.parseInt(parts[1].strip());
            String base64 = parts[2].strip();
            Base64.getDecoder().decode(base64); // vérifie avant d'envoyer
            ObjectNode out = MAPPER.createObjectNode();
            out.put("mime", "image/jpeg");
            out.put("width", width);
            out.put("height", height);
            out.put("base64", base64);
            String json = MAPPER.writeValueAsString(out);
            return ToolOutcome.ok(json, false, json.length());
        } catch (IOException | IllegalArgumentException e) {
            return ToolOutcome.error("uia_failed", "La capture de Teams a rendu une sortie illisible.");
        }
    }

    // ------------------------------------------------------------------ processus

    /** Une exécution du script : soit un résultat à lire, soit déjà une issue (erreur). */
    private static final class Run {
        ProcessRunner.ProcessResult result;
        ToolOutcome outcome;

        String payload(String marker) {
            for (String line : result.stdout()) {
                if (line.startsWith(marker)) {
                    return line.substring(marker.length());
                }
            }
            return null;
        }
    }

    private Run run(String script) {
        String source;
        try {
            source = script(script);
        } catch (IOException e) {
            Run run = new Run();
            run.outcome = ToolOutcome.error("uia_failed", "Script de lecture introuvable dans ce runner.");
            return run;
        }
        return runSource(source, PROCESS_TIMEOUT_MS);
    }

    private Run runSource(String source, long timeoutMs) {
        Run run = new Run();
        try {
            run.result = processes.run(commandLine(powershell, source), null, timeoutMs);
        } catch (IOException e) {
            run.outcome = ToolOutcome.error("uia_failed", "PowerShell n'a pas pu être lancé sur ce poste.");
            return run;
        }
        if (run.result.timedOut()) {
            run.outcome = ToolOutcome.error("timeout", "Teams n'a pas répondu à temps.");
            return run;
        }
        for (String line : run.result.stdout()) {
            if (line.startsWith("CGERR:")) {
                run.outcome = errorOf(line.substring("CGERR:".length()));
                return run;
            }
        }
        return run;
    }

    /** {@code powershell.exe -NoProfile -NonInteractive -ExecutionPolicy Bypass -EncodedCommand <UTF-16LE base64>}. */
    static List<String> commandLine(String powershell, String source) {
        List<String> line = new ArrayList<>();
        line.add(powershell);
        line.add("-NoProfile");
        line.add("-NonInteractive");
        line.add("-ExecutionPolicy");
        line.add("Bypass");
        line.add("-EncodedCommand");
        line.add(Base64.getEncoder().encodeToString(source.getBytes(StandardCharsets.UTF_16LE)));
        return List.copyOf(line);
    }

    static String script(String name) throws IOException {
        try (InputStream in = TeamsUiaTools.class.getResourceAsStream(name)) {
            if (in == null) {
                throw new IOException("ressource absente : " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** {@code <code>:<détail>} posé par le script. */
    static ToolOutcome errorOf(String rest) {
        int colon = rest.indexOf(':');
        String code = colon < 0 ? rest.strip() : rest.substring(0, colon).strip();
        String detail = colon < 0 ? "" : rest.substring(colon + 1).strip();
        return switch (code) {
            case "teams_closed" -> ToolOutcome.error("teams_closed", "Teams n'est pas ouvert sur ce poste.");
            case "no_conversation" -> ToolOutcome.error("no_conversation",
                    "Aucune conversation ouverte dans Teams : ouvrez-la, messages visibles à l'écran.");
            case "teams_minimized" -> ToolOutcome.error("teams_minimized",
                    "Teams est réduit : affichez sa fenêtre pour la capture.");
            case "capture_too_large" -> ToolOutcome.error("uia_failed", "La capture de Teams est trop lourde.");
            case "no_list" -> ToolOutcome.error("uia_failed", "La liste des conversations de Teams est introuvable.");
            case "not_found" -> ToolOutcome.error("not_found", "Conversation introuvable dans la liste de Teams.");
            case "not_selectable" -> ToolOutcome.error("uia_failed", "Teams ne laisse pas ouvrir cette conversation.");
            // F-303 : le dépôt d'un brouillon.
            case "title_mismatch" -> ToolOutcome.error("title_mismatch",
                    "Teams ne montre pas la bonne conversation : rien n'a été déposé.");
            case "no_editor" -> ToolOutcome.error("uia_failed", "La zone de saisie de Teams est introuvable.");
            case "draft_present" -> ToolOutcome.error("draft_present",
                    "Un brouillon est déjà en cours dans cette conversation : il n'a pas été touché.");
            case "focus_lost" -> ToolOutcome.error("focus_lost", "Teams n'a pas le focus clavier : "
                    + (detail.isEmpty() ? "rien n'a été déposé." : shorten(detail) + "."));
            case "paste_failed" -> ToolOutcome.error("paste_failed",
                    "Le texte n'est pas apparu dans la zone de saisie de Teams.");
            case "mention_cleanup" -> ToolOutcome.error("mention_cleanup", shorten(detail));
            case "invalid_input" -> ToolOutcome.error("invalid_input", "Dépôt Teams : " + shorten(detail));
            default -> ToolOutcome.error("uia_failed", "La lecture de Teams a échoué"
                    + (detail.isEmpty() ? "." : " : " + shorten(detail)));
        };
    }

    private static ToolOutcome failed(ProcessRunner.ProcessResult result) {
        List<String> useful = new ArrayList<>();
        for (String line : result.stderr()) {
            String l = line.strip();
            // PowerShell lancé par -EncodedCommand écrit sa progression en CLIXML sur la sortie d'erreur.
            if (!l.isEmpty() && !l.startsWith("#< CLIXML") && !l.startsWith("<Objs")) {
                useful.add(l);
            }
        }
        String detail = useful.isEmpty() ? "code " + result.exitCode()
                : String.join(" ", useful.subList(Math.max(0, useful.size() - 3), useful.size()));
        return ToolOutcome.error("uia_failed", "La lecture de Teams a échoué : " + shorten(detail));
    }

    private static String shorten(String text) {
        return text.length() > MAX_ERROR_CHARS ? text.substring(0, MAX_ERROR_CHARS) + "…" : text;
    }
}
