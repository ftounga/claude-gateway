package fr.claudegateway.atelier.routine;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import fr.claudegateway.atelier.AtelierChatService;
import fr.claudegateway.atelier.AtelierChatService.AtelierChatResult;
import fr.claudegateway.atelier.AtelierMcpTurnLauncher;
import fr.claudegateway.atelier.SubjectPasses;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.live.LiveTurn;
import fr.claudegateway.atelier.live.LiveTurnRegistry;
import fr.claudegateway.atelier.skills.SkillCatalogService;

/**
 * <b>Un sujet, un passage</b> (F-296 / SF-296-05) — lance le skill dans le terminal de chaque sujet déclaré, l'un après
 * l'autre, par le même mécanisme qu'une routine (tour vivant sans écran, F-183 / F-84) : même modèle, même effort,
 * mêmes outils (justesse avant coût). Le passage part en contexte neuf (SF-296-04) ; son résultat est rendu tel quel.
 *
 * <p>Isolation : seuls les terminaux du compte ({@code user_id}) sur le poste du terminal de lancement sont candidats.
 * Un sujet occupé n'est jamais interrompu : son passage est INCOMPLET et nommé. Le plafond en dollars de la routine,
 * s'il existe, est réparti à parts égales entre les passages et le tour d'agrégation.</p>
 */
@Service
public class SubjectPassRunner implements SubjectPasses {

    private static final Logger log = LoggerFactory.getLogger(SubjectPassRunner.class);

    private final AtelierChatService chatService;
    private final LiveTurnRegistry liveTurns;
    private final AtelierMcpTurnLauncher headless;
    private final WorkspaceRepository workspaces;
    private final SkillCatalogService skills;

    public SubjectPassRunner(AtelierChatService chatService, LiveTurnRegistry liveTurns,
            AtelierMcpTurnLauncher headless, WorkspaceRepository workspaces, SkillCatalogService skills) {
        this.chatService = chatService;
        this.liveTurns = liveTurns;
        this.headless = headless;
        this.workspaces = workspaces;
        this.skills = skills;
    }

    /** Se fait connaître du service de conversation (port, sans dépendance circulaire). */
    @jakarta.annotation.PostConstruct
    void register() {
        chatService.setSubjectPasses(this);
    }

    @Override
    public List<Pass> run(UUID userId, Workspace launch, String skill, String skillContent, List<String> subjects,
            BigDecimal capUsd, Consumer<String> progress) {
        List<Pass> passes = new ArrayList<>();
        if (subjects == null || subjects.isEmpty()) {
            return passes;
        }
        List<Workspace> candidates = launch.getHostId() == null
                ? workspaces.findByUserIdAndHostIdIsNull(userId)
                : workspaces.findByUserIdAndHostId(userId, launch.getHostId());
        BigDecimal share = capUsd == null ? null
                : capUsd.divide(BigDecimal.valueOf(subjects.size() + 1L), 4, RoundingMode.HALF_UP);
        for (String subject : subjects) {
            Pass pass;
            try {
                pass = passOne(userId, launch, skill, skillContent, subject, candidates, share);
            } catch (RuntimeException ex) {
                log.warn("Passage par sujet en échec (sujet={}, cause={})", subject, ex.getClass().getSimpleName());
                pass = Pass.incomplete(subject, "échec inattendu (" + ex.getClass().getSimpleName() + ")");
            }
            passes.add(pass);
            log.info("PASSAGE_PAR_SUJET skill={} sujet={} complet={} motif={}", skill, subject, pass.complete(),
                    pass.reason());
            if (progress != null) {
                progress.accept(SubjectPasses.label(pass));
            }
        }
        return passes;
    }

    /** Le terminal d'un sujet : par son nom, sinon par le dernier segment de son dossier (casse ignorée). */
    static Optional<Workspace> subjectWorkspace(List<Workspace> candidates, String subject) {
        String wanted = subject.strip().toLowerCase(Locale.ROOT);
        Optional<Workspace> byName = candidates.stream()
                .filter(w -> w.getMergedIntoId() == null && w.getArchivedAt() == null)
                .filter(w -> w.getName() != null && w.getName().strip().toLowerCase(Locale.ROOT).equals(wanted))
                .findFirst();
        if (byName.isPresent()) {
            return byName;
        }
        return candidates.stream()
                .filter(w -> w.getMergedIntoId() == null && w.getArchivedAt() == null)
                .filter(w -> wanted.equals(lastSegment(w.getProjectPath())))
                .findFirst();
    }

    private static String lastSegment(String path) {
        if (path == null || path.isBlank()) {
            return null;
        }
        String p = path.strip().replace('\\', '/');
        while (p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        return p.substring(p.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
    }

    private Pass passOne(UUID userId, Workspace launch, String skill, String skillContent, String subject,
            List<Workspace> candidates, BigDecimal share) {
        Optional<Workspace> found = subjectWorkspace(candidates, subject);
        if (found.isEmpty()) {
            return Pass.incomplete(subject, "aucun terminal de ce nom sur le poste");
        }
        Workspace ws = found.get();
        if (ws.getId().equals(launch.getId())) {
            return Pass.incomplete(subject, "c'est le terminal de lancement (agrégé par le tour lui-même)");
        }
        boolean loadable;
        try {
            loadable = skills.load(userId, ws, skill).isPresent();
        } catch (RuntimeException ex) {
            loadable = false;
        }
        String demand = SubjectPasses.demand(skill, subject, loadable ? null : skillContent);
        Optional<LiveTurn> opened = liveTurns.openIfIdle(userId, ws.getId(), demand);
        if (opened.isEmpty()) {
            return Pass.incomplete(subject, "sujet occupé, un tour y tourne déjà");
        }
        LiveTurn turn = opened.get();
        AtomicBoolean machineLost = new AtomicBoolean(false);
        chatService.muteOutcomePush(userId, ws.getId());
        try {
            turn.publish("started", Map.of("turnId", turn.turnId().toString(), "startedAt", turn.startedAtMs()));
            if (share != null) {
                chatService.capSpend(userId, ws.getId(), share);
            }
            AtelierChatResult result = chatService.chatStreaming(userId, ws.getId(), demand,
                    headless.headlessListener(turn, () -> machineLost.set(true)));
            Map<String, Object> done = new java.util.LinkedHashMap<>();
            done.put("reply", result.reply());
            done.put("messageId", result.messageId() == null ? null : result.messageId().toString());
            done.put("budgetReached", result.budgetReached());
            done.put("followUp", false);
            turn.publish("done", done);
            String reason = result.interrupted() ? "interrompu"
                    : result.budgetReached() ? "plafond atteint"
                    : machineLost.get() || result.stoppedByMachine() ? "poste perdu en cours de passage"
                    : null;
            return new Pass(subject, reason == null, reason, SubjectPasses.resultOf(result.reply()),
                    result.costUsd() == null ? BigDecimal.ZERO : result.costUsd());
        } catch (RuntimeException ex) {
            turn.publish("error", Map.of("error", "subject_pass_failed"));
            log.warn("Passage par sujet en échec (sujet={}, cause={})", subject, ex.getClass().getSimpleName());
            return Pass.incomplete(subject, "échec du tour (" + ex.getClass().getSimpleName() + ")");
        } finally {
            chatService.releaseSpendCap(userId, ws.getId());
            chatService.unmuteOutcomePush(userId, ws.getId());
            liveTurns.close(turn);
        }
    }
}
