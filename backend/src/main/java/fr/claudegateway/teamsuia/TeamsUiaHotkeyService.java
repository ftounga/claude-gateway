package fr.claudegateway.teamsuia;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import fr.claudegateway.atelier.AtelierMcpTurnLauncher;
import fr.claudegateway.atelier.TeamsCardRef;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.push.PushEvent;
import fr.claudegateway.push.PushNotificationService;
import fr.claudegateway.runner.RunnerStatusService;
import fr.claudegateway.runner.channel.RunnerCallResult;
import fr.claudegateway.runner.channel.RunnerTarget;
import fr.claudegateway.runner.host.RunnerHost;
import fr.claudegateway.runner.host.RunnerHostService;
import fr.claudegateway.runner.relay.RunnerCallRouter;

/**
 * <b>Le raccourci clavier Teams du poste</b> (F-283 / SF-283-04) : réglage dans la carte du poste (désactivé par
 * défaut, combinaison, sujet visé), transmis au runner qui lance et supervise l'écoute ; à chaque appui, le
 * runner prévient la gateway ({@link #press}), qui fait la même chose que le bouton « Teams » du sujet
 * (SF-283-03) et <b>envoie</b> le bloc au sujet — nouveau tour, ou précision si un tour tourne (F-282).
 *
 * <p><b>F-285 / SF-285-03 (D5)</b> : par défaut, l'appui ne transmet plus rien à l'agent. Il dépose une carte
 * <b>en attente de validation</b> dans le sujet (collecte {@code PENDING}), prévient le téléphone (push sans nom ni
 * contenu) et rend au runner de quoi afficher une bulle « Valider » sur le poste. La validation ({@link #validate})
 * fait ce que faisait l'appui. Le réglage du poste « Envoyer sans confirmation » garde l'envoi direct.</p>
 */
@Service
public class TeamsUiaHotkeyService {

    private static final Logger log = LoggerFactory.getLogger(TeamsUiaHotkeyService.class);

    /** Capacité du runner : il sait écouter un raccourci global. */
    public static final String CAPABILITY = "teams-uia-hotkey";
    public static final String TOOL = "uia_teams_hotkey";
    public static final String DEFAULT_COMBO = "Ctrl+Alt+T";
    static final long PUSH_TIMEOUT_MS = 15_000L;
    private static final Pattern COMBO = Pattern.compile(
            "^((ctrl|alt|shift|win)\\+){1,4}([a-z0-9]|f([1-9]|1[0-2]))$");

    /** Un sujet proposé dans la carte du poste. */
    public record Subject(UUID id, String name) {
    }

    /** Le réglage tel que la carte du poste le lit. */
    public record Settings(boolean enabled, String combo, UUID workspaceId, List<Subject> subjects,
            boolean supported, String notice, boolean sendWithoutConfirm) {

        public Settings(boolean enabled, String combo, UUID workspaceId, List<Subject> subjects, boolean supported,
                String notice) {
            this(enabled, combo, workspaceId, subjects, supported, notice, false);
        }
    }

    /**
     * Ce que la carte envoie. {@code sendWithoutConfirm} (F-285 / SF-285-03) : {@code null} garde le réglage en
     * place (ancien écran).
     */
    public record Update(boolean enabled, String combo, UUID workspaceId, Boolean sendWithoutConfirm) {

        public Update(boolean enabled, String combo, UUID workspaceId) {
            this(enabled, combo, workspaceId, null);
        }
    }

    /**
     * Réponse à un appui (ou à une validation), lue par le runner (une ligne dans sa console). {@code pending}
     * (F-285 / SF-285-03) : une carte attend sa validation — {@code collectionId} et {@code summary} servent à la
     * bulle du poste.
     */
    public record PressResult(boolean sent, String message, boolean pending, UUID collectionId, String summary) {

        public PressResult(boolean sent, String message) {
            this(sent, message, false, null, null);
        }
    }

    private final TeamsUiaHotkeyRepository repository;
    private final RunnerHostService hostService;
    private final RunnerStatusService statusService;
    private final WorkspaceRepository workspaceRepository;
    private final TeamsUiaCollectService collectService;
    private final AtelierMcpTurnLauncher launcher;
    private final RunnerCallRouter router;
    private final ObjectMapper objectMapper;
    private PushNotificationService push;

    /** F-285 / SF-285-03 : la notification « à valider » (absente en test unitaire). */
    @Autowired(required = false)
    void setPush(PushNotificationService push) {
        this.push = push;
    }

    public TeamsUiaHotkeyService(TeamsUiaHotkeyRepository repository, RunnerHostService hostService,
            RunnerStatusService statusService, WorkspaceRepository workspaceRepository,
            TeamsUiaCollectService collectService, AtelierMcpTurnLauncher launcher, RunnerCallRouter router,
            ObjectMapper objectMapper) {
        this.repository = repository;
        this.hostService = hostService;
        this.statusService = statusService;
        this.workspaceRepository = workspaceRepository;
        this.collectService = collectService;
        this.launcher = launcher;
        this.router = router;
        this.objectMapper = objectMapper;
    }

    /** Le réglage du poste (poste possédé, sinon 404). */
    public Settings settings(UUID userId, UUID hostId) {
        RunnerHost host = hostService.requireOwned(userId, hostId);
        TeamsUiaHotkey row = repository.findByHostIdAndUserId(hostId, userId).orElse(null);
        Set<String> caps = hostService.declaredCapabilities(host.getId());
        boolean supported = caps.contains(CAPABILITY);
        String notice = supported ? null
                : caps.contains(TeamsUiaService.CAPABILITY_OFF) ? TeamsUiaService.MSG_NOT_WINDOWS
                        : "Mettez à jour le runner de ce poste pour utiliser le raccourci.";
        return new Settings(row != null && row.isEnabled(), row == null ? DEFAULT_COMBO : row.getCombo(),
                row == null ? null : row.getWorkspaceId(), subjects(userId, hostId), supported, notice,
                row != null && row.isSendWithoutConfirm());
    }

    /**
     * Enregistre le réglage et le transmet au runner s'il est connecté.
     *
     * @throws TeamsUiaException combinaison incomprise, sujet absent ou d'un autre poste
     */
    public Settings update(UUID userId, UUID hostId, Update update) {
        RunnerHost host = hostService.requireOwned(userId, hostId);
        String combo = normalizeCombo(update.combo());
        if (combo == null) {
            throw new TeamsUiaException("invalid_input",
                    "Combinaison non comprise : Ctrl, Alt ou Win, puis une lettre, un chiffre ou F1 à F12 "
                            + "(ex. Ctrl+Alt+T).");
        }
        if (update.enabled() && update.workspaceId() == null) {
            throw new TeamsUiaException("invalid_input", "Choisissez le sujet qui recevra la conversation.");
        }
        if (update.workspaceId() != null) {
            Workspace workspace = workspaceRepository.findByIdAndUserId(update.workspaceId(), userId)
                    .orElseThrow(() -> new TeamsUiaException("invalid_input", "Sujet introuvable."));
            if (!hostId.equals(workspace.getHostId())) {
                throw new TeamsUiaException("invalid_input", "Ce sujet n'est pas sur ce poste.");
            }
        }
        TeamsUiaHotkey row = repository.findByHostIdAndUserId(hostId, userId)
                .orElseGet(() -> TeamsUiaHotkey.builder().hostId(hostId).userId(userId).build());
        row.setEnabled(update.enabled());
        row.setCombo(combo);
        row.setWorkspaceId(update.workspaceId());
        if (update.sendWithoutConfirm() != null) {
            row.setSendWithoutConfirm(update.sendWithoutConfirm());
        }
        row.setUpdatedAt(OffsetDateTime.now());
        repository.save(row);
        String notice = push(userId, host, row);
        Settings settings = settings(userId, hostId);
        return new Settings(settings.enabled(), settings.combo(), settings.workspaceId(), settings.subjects(),
                settings.supported(), notice != null ? notice : settings.notice(), settings.sendWithoutConfirm());
    }

    /** Ce que le runner lit à son démarrage (jeton du poste). */
    public Update runnerConfig(UUID userId, UUID hostId) {
        return repository.findByHostIdAndUserId(hostId, userId)
                .map(row -> new Update(row.isEnabled(), row.getCombo(), null))
                .orElse(new Update(false, DEFAULT_COMBO, null));
    }

    /** Un appui sur le raccourci, signalé par le runner du poste (jeton du poste). */
    public PressResult press(UUID userId, UUID hostId) {
        TeamsUiaHotkey row = repository.findByHostIdAndUserId(hostId, userId).orElse(null);
        if (row == null || !row.isEnabled() || row.getWorkspaceId() == null) {
            return new PressResult(false, "Raccourci désactivé ou sans sujet choisi.");
        }
        TeamsUiaCollectService.CollectResult result;
        try {
            // F-285 / SF-285-03 : la collecte du raccourci est une carte EN ATTENTE ; rien n'est consommé ici.
            result = collectService.collect(userId, row.getWorkspaceId(), false, "raccourci",
                    TeamsUiaCollection.STATUS_PENDING);
        } catch (TeamsUiaException e) {
            return new PressResult(false, e.getMessage());
        } catch (RuntimeException e) {
            log.warn("Raccourci Teams : sujet illisible (poste={})", hostId);
            return new PressResult(false, "Le sujet choisi est introuvable : réglez le raccourci dans la carte du poste.");
        }
        if (result.newCount() == 0 || result.block() == null) {
            collectService.cancel(userId, row.getWorkspaceId(), result.id());
            return new PressResult(false, "Aucun nouveau message dans « " + result.title() + " ».");
        }
        if (row.isSendWithoutConfirm()) {
            return send(userId, row.getWorkspaceId(), result);
        }
        // F-285 / SF-285-03 (D5) : JAMAIS de tour avant la validation. Le téléphone est prévenu (sans nom ni
        // contenu) ; le runner affiche la bulle « Valider » avec le résumé.
        String subject = workspaceRepository.findByIdAndUserId(row.getWorkspaceId(), userId)
                .map(Workspace::getName).orElse("le sujet");
        if (push != null) {
            push.notify(userId, row.getWorkspaceId(), PushEvent.TEAMS_AWAITING_VALIDATION,
                    "/atelier/" + row.getWorkspaceId());
        }
        String summary = summaryOf(result, subject);
        return new PressResult(false, summary, true, result.id(), summary);
    }

    /**
     * F-285 / SF-285-03 — <b>valider</b> une carte en attente du raccourci : ce que faisait l'appui (tour, ou
     * précision si un tour tourne), avec la carte rattachée au message. Si la file de précisions est pleine, la
     * carte reste en attente.
     *
     * @throws TeamsUiaCollectionNotFoundException carte inconnue, d'autrui ou d'un autre sujet
     * @throws TeamsUiaException carte déjà envoyée ou écartée
     */
    public PressResult validate(UUID userId, UUID workspaceId, UUID collectionId) {
        return send(userId, workspaceId, collectService.requirePending(userId, workspaceId, collectionId));
    }

    /**
     * F-285 / SF-285-03 — la validation depuis la bulle du poste (jeton du poste) : la carte doit appartenir au
     * compte du jeton ET à un sujet de ce poste, sinon 404.
     */
    public PressResult validateFromHost(UUID userId, UUID hostId, UUID collectionId) {
        UUID workspaceId = collectService.workspaceOf(userId, collectionId);
        Workspace workspace = workspaceRepository.findByIdAndUserId(workspaceId, userId).orElse(null);
        if (workspace == null || !hostId.equals(workspace.getHostId())) {
            throw new TeamsUiaCollectionNotFoundException(TeamsUiaCollectService.NOT_FOUND);
        }
        return validate(userId, workspaceId, collectionId);
    }

    /** L'envoi : le tour (ou la précision) d'abord, puis la consommation — une file pleine ne consomme rien. */
    private PressResult send(UUID userId, UUID workspaceId, TeamsUiaCollectService.CollectResult result) {
        // F-285 / SF-285-01 : la marque rattache la carte Teams au message du fil.
        String message = TeamsCardRef.attach(messageOf(result), result.id());
        AtelierMcpTurnLauncher.LaunchResult launched =
                launcher.launch(userId, workspaceId, message, "Raccourci Teams");
        if (launched.steerRejected()) {
            return new PressResult(false, "Un tour tourne et sa file de précisions est pleine : réessayez.");
        }
        collectService.commit(userId, workspaceId, result.id());
        return new PressResult(true, result.newCount() + " message(s) de « " + result.title() + " » envoyé(s)"
                + (launched.steered() ? " en précision du tour en cours." : "."));
    }

    /** « Teams → Lot 4 · 3 messages de Naïma Kherbouche, à valider » (bulle du poste, console du runner). */
    static String summaryOf(TeamsUiaCollectService.CollectResult result, String subject) {
        List<String> authors = new ArrayList<>();
        for (TeamsUiaCollectService.PreviewMessage m : result.messages()) {
            String author = m.mine() || m.author() == null ? null : m.author().strip();
            if (author != null && !author.isEmpty() && !authors.contains(author)) {
                authors.add(author);
            }
        }
        String from = authors.isEmpty() ? "" : " de " + String.join(", ", authors.subList(0, Math.min(2,
                authors.size()))) + (authors.size() > 2 ? "…" : "");
        int n = result.newCount();
        return "Teams → " + subject + " · " + n + (n > 1 ? " messages" : " message") + from + ", à valider";
    }

    /** Le bloc, puis les captures en marqueurs « [Image #N = chemin] » (F-282 les rattache au bon tour). */
    static String messageOf(TeamsUiaCollectService.CollectResult result) {
        StringBuilder message = new StringBuilder(result.block());
        int n = 0;
        for (var file : result.deposits()) {
            message.append(n == 0 ? "\n" : " ").append("[Image #").append(++n).append(" = ").append(file.path())
                    .append(']');
        }
        return message.toString();
    }

    private String push(UUID userId, RunnerHost host, TeamsUiaHotkey row) {
        if (!hostService.declaredCapabilities(host.getId()).contains(CAPABILITY)
                || !statusService.statusOf(userId, host).connected()) {
            return null; // le runner lira le réglage à son prochain démarrage
        }
        ObjectNode payload = objectMapper.createObjectNode();
        payload.put("enabled", row.isEnabled());
        payload.put("combo", row.getCombo());
        RunnerCallResult result = router.call(new RunnerTarget(host.getId(), null, ""), UUID.randomUUID().toString(),
                TOOL, payload, PUSH_TIMEOUT_MS);
        if (!result.ok()) {
            return "Réglage enregistré, mais le poste l'a refusé : "
                    + (result.errorMessage() == null ? "erreur inconnue." : result.errorMessage());
        }
        return null;
    }

    private List<Subject> subjects(UUID userId, UUID hostId) {
        List<Subject> subjects = new ArrayList<>();
        for (Workspace w : workspaceRepository.findByUserIdAndHostId(userId, hostId)) {
            if (w.isRunnerTarget() && !w.isTeamsTerminal()) {
                subjects.add(new Subject(w.getId(), w.getName()));
            }
        }
        subjects.sort((a, b) -> String.valueOf(a.name()).compareToIgnoreCase(String.valueOf(b.name())));
        return subjects;
    }

    /** « ctrl + alt + t » ⇒ « Ctrl+Alt+T » ; {@code null} si incomprise. */
    static String normalizeCombo(String raw) {
        String value = raw == null || raw.isBlank() ? DEFAULT_COMBO : raw;
        String compact = value.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
        if (compact.length() > 32 || !COMBO.matcher(compact).matches()) {
            return null;
        }
        String[] parts = compact.split("\\+");
        boolean strong = false;
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i];
            if (i < parts.length - 1) {
                strong |= !"shift".equals(p);
                out.append(Character.toUpperCase(p.charAt(0))).append(p.substring(1)).append('+');
            } else {
                out.append(p.toUpperCase(Locale.ROOT));
            }
        }
        return strong ? out.toString() : null;
    }
}
