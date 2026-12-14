package fr.claudegateway.teamsuia;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import fr.claudegateway.atelier.AtelierMessage;
import fr.claudegateway.atelier.AtelierMessageRepository;
import fr.claudegateway.atelier.TeamsCardRef;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceService;
import fr.claudegateway.quota.ProviderPricingProperties;

/**
 * <b>Traiter les sujets en parallèle</b> (F-300 / SF-300-04) — les cartes Teams déposées par la ventilation sont
 * traitées par l'agent de chaque sujet (un tour sans écran par carte, exactement le message du 💬), plusieurs sujets à
 * la fois et bornés ; puis un compte rendu par sujet est posé dans le fil du terminal du poste.
 *
 * <p>Asynchrone (traitement lourd) : {@link #start} rend la main ; l'état se lit par {@link #status}. Un sujet occupé
 * n'est jamais interrompu (INCOMPLET, cartes conservées). Le plafond du traitement est réparti entre les sujets puis
 * entre leurs cartes. Isolation : tout est lu sous {@code user_id}, sujets du poste du terminal.</p>
 */
@Service
public class TeamsRoutingProcessor {

    private static final Logger log = LoggerFactory.getLogger(TeamsRoutingProcessor.class);

    static final String NOTHING = "Aucune carte en attente à traiter.";
    static final String BUSY = "Un traitement est déjà en cours.";
    static final int MAX_CONCURRENT_CEILING = 4;
    static final int DONE_CHARS = 300;
    private static final Pattern ESSENTIEL = Pattern.compile("<<essentiel>>(.*?)<</essentiel>>", Pattern.DOTALL);

    /** L'état d'un sujet pendant / après le traitement. */
    public record SubjectStatus(String name, UUID workspaceId, String status, String reason) {
    }

    /** L'état du traitement d'un relevé. */
    public record ProcessView(boolean running, List<SubjectStatus> subjects, BigDecimal costEur, String report) {
    }

    /** Un lot : un sujet et ses propositions à traiter, dans l'ordre du relevé. */
    record Batch(Workspace subject, List<TeamsRoutingProposal> proposals) {
    }

    /** Ce qu'un sujet a donné. */
    record SubjectResult(Batch batch, String reason, String reply, BigDecimal costUsd, int processed, int left) {
    }

    private final WorkspaceService workspaceService;
    private final TeamsRoutingService routing;
    private final TeamsRoutingProposalRepository proposals;
    private final TeamsUiaCollectService collectService;
    private final TeamsUiaCollectionRepository collections;
    private final TeamsCardTurn cardTurn;
    private final AtelierMessageRepository messages;
    private final ProviderPricingProperties pricing;
    private final int maxConcurrent;
    private final BigDecimal capEur;
    private final ExecutorService coordinator = Executors.newCachedThreadPool(daemon("teams-routing"));
    private final ExecutorService subjects;
    private final Set<UUID> running = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Progress> states = new ConcurrentHashMap<>();

    /** L'état mutable d'un traitement (mémoire du pod). */
    private static final class Progress {
        final Map<UUID, SubjectStatus> subjects = java.util.Collections.synchronizedMap(new LinkedHashMap<>());
        volatile boolean running = true;
        volatile BigDecimal costEur = BigDecimal.ZERO;
        volatile String report;
        final Instant startedAt = Instant.now();
    }

    public TeamsRoutingProcessor(WorkspaceService workspaceService, TeamsRoutingService routing,
            TeamsRoutingProposalRepository proposals, TeamsUiaCollectService collectService,
            TeamsUiaCollectionRepository collections, TeamsCardTurn cardTurn, AtelierMessageRepository messages,
            ProviderPricingProperties pricing,
            @Value("${app.teams-routing.max-concurrent:3}") int maxConcurrent,
            @Value("${app.teams-routing.process-cap-eur:6}") BigDecimal capEur) {
        this.workspaceService = workspaceService;
        this.routing = routing;
        this.proposals = proposals;
        this.collectService = collectService;
        this.collections = collections;
        this.cardTurn = cardTurn;
        this.messages = messages;
        this.pricing = pricing;
        this.maxConcurrent = Math.max(1, Math.min(MAX_CONCURRENT_CEILING, maxConcurrent));
        this.capEur = capEur == null || capEur.signum() <= 0 ? null : capEur;
        this.subjects = Executors.newFixedThreadPool(this.maxConcurrent, daemon("teams-routing-subject"));
    }

    @jakarta.annotation.PreDestroy
    void shutdown() {
        coordinator.shutdownNow();
        subjects.shutdownNow();
    }

    int maxConcurrent() {
        return maxConcurrent;
    }

    /**
     * Lance le traitement des cartes en attente du relevé ; rend la main aussitôt.
     *
     * @throws TeamsUiaException hors terminal du poste, rien à traiter, ou un traitement en cours
     */
    public ProcessView start(UUID userId, UUID workspaceId, UUID collectionId) {
        Workspace central = workspaceService.requireOwned(userId, workspaceId);
        TeamsUiaCollectService.requireCentral(central);
        List<Batch> batches = batches(userId, central, collectionId);
        if (batches.isEmpty()) {
            throw new TeamsUiaException("nothing_to_process", NOTHING);
        }
        if (!running.add(central.getId())) {
            throw new TeamsUiaException("busy", BUSY);
        }
        Progress progress = new Progress();
        batches.forEach(b -> progress.subjects.put(b.subject().getId(),
                new SubjectStatus(b.subject().getName(), b.subject().getId(), "EN_ATTENTE", null)));
        states.put(collectionId, progress);
        purgeOld();
        try {
            coordinator.submit(() -> runAll(userId, central, collectionId, batches, progress));
        } catch (RuntimeException e) {
            running.remove(central.getId());
            progress.running = false;
            throw e;
        }
        return view(progress);
    }

    /** Après un dépôt (SF-300-02) : lance le traitement si le poste l'a demandé (« traitement enchaîné »). */
    public void afterDeposit(UUID userId, UUID workspaceId, UUID collectionId) {
        try {
            if (routing.settings(userId, workspaceId).autoProcess()) {
                start(userId, workspaceId, collectionId);
            }
        } catch (TeamsUiaException e) {
            log.debug("Traitement enchaîné non lancé ({})", e.code());
        }
    }

    /** L'état du traitement d'un relevé (terminal du poste, compte du relevé). */
    public ProcessView status(UUID userId, UUID workspaceId, UUID collectionId) {
        Workspace central = workspaceService.requireOwned(userId, workspaceId);
        TeamsUiaCollectService.requireCentral(central);
        collections.findByIdAndUserIdAndWorkspaceId(collectionId, userId, workspaceId)
                .orElseThrow(() -> new TeamsUiaCollectionNotFoundException(TeamsUiaCollectService.NOT_FOUND));
        Progress progress = states.get(collectionId);
        return progress == null ? new ProcessView(false, List.of(), BigDecimal.ZERO, null) : view(progress);
    }

    /** Les lots : par sujet, les propositions décidées vers lui dont la carte attend encore. */
    List<Batch> batches(UUID userId, Workspace central, UUID collectionId) {
        Map<UUID, Workspace> candidates = new LinkedHashMap<>();
        routing.candidates(userId, central.getHostId()).forEach(w -> candidates.put(w.getId(), w));
        Map<UUID, List<TeamsRoutingProposal>> bySubject = new LinkedHashMap<>();
        for (TeamsRoutingProposal p : proposals.findByUserIdAndCollectionIdOrderByPositionAsc(userId, collectionId)) {
            UUID target = p.getFinalWorkspaceId();
            if (target == null || p.getDepositedCollectionId() == null || !candidates.containsKey(target)) {
                continue;
            }
            boolean pending = collections.findByIdAndUserIdAndWorkspaceId(p.getDepositedCollectionId(), userId, target)
                    .map(c -> TeamsUiaCollection.STATUS_PENDING.equals(c.getStatus())).orElse(false);
            if (pending) {
                bySubject.computeIfAbsent(target, k -> new ArrayList<>()).add(p);
            }
        }
        List<Batch> out = new ArrayList<>();
        bySubject.forEach((id, list) -> out.add(new Batch(candidates.get(id), list)));
        return out;
    }

    private void runAll(UUID userId, Workspace central, UUID collectionId, List<Batch> batches, Progress progress) {
        try {
            BigDecimal capUsd = capEur == null ? null : pricing.usdOf(capEur);
            BigDecimal share = capUsd == null ? null
                    : capUsd.divide(BigDecimal.valueOf(batches.size()), 4, RoundingMode.HALF_UP);
            List<Future<SubjectResult>> futures = new ArrayList<>();
            for (Batch batch : batches) {
                futures.add(subjects.submit(() -> runSubject(userId, batch, share, progress)));
            }
            List<SubjectResult> results = new ArrayList<>();
            for (int i = 0; i < futures.size(); i++) {
                try {
                    results.add(futures.get(i).get());
                } catch (Exception e) {
                    if (e instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                    }
                    Batch b = batches.get(i);
                    results.add(new SubjectResult(b, "échec inattendu (" + e.getClass().getSimpleName() + ")", null,
                            BigDecimal.ZERO, 0, b.proposals().size()));
                }
            }
            BigDecimal totalUsd = results.stream().map(SubjectResult::costUsd).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal eur = pricing.eur(totalUsd);
            progress.costEur = eur == null ? BigDecimal.ZERO : eur;
            String text = report(results, unfiled(userId, collectionId), progress.costEur);
            progress.report = text;
            post(userId, central.getId(), text);
        } catch (RuntimeException e) {
            log.warn("Ventilation Teams : traitement en échec ({})", e.getClass().getSimpleName());
        } finally {
            progress.running = false;
            running.remove(central.getId());
        }
    }

    /** Les cartes d'un sujet, l'une après l'autre ; la part du plafond est répartie entre elles. */
    SubjectResult runSubject(UUID userId, Batch batch, BigDecimal share, Progress progress) {
        UUID subjectId = batch.subject().getId();
        String name = batch.subject().getName();
        progress.subjects.put(subjectId, new SubjectStatus(name, subjectId, "EN_COURS", null));
        BigDecimal perCard = share == null ? null
                : share.divide(BigDecimal.valueOf(batch.proposals().size()), 4, RoundingMode.HALF_UP);
        BigDecimal cost = BigDecimal.ZERO;
        StringBuilder replies = new StringBuilder();
        String reason = null;
        int processed = 0;
        for (TeamsRoutingProposal p : batch.proposals()) {
            TeamsUiaCollectService.CollectResult card;
            try {
                card = collectService.requirePending(userId, subjectId, p.getDepositedCollectionId());
            } catch (RuntimeException e) {
                continue; // validée ou écartée entre-temps dans le sujet : rien à faire
            }
            String message = TeamsCardRef.attach(TeamsUiaHotkeyService.messageOf(card), card.id());
            TeamsCardTurn.Outcome outcome = cardTurn.run(userId, subjectId, message, perCard);
            cost = cost.add(outcome.costUsd() == null ? BigDecimal.ZERO : outcome.costUsd());
            if (outcome.started()) {
                // Le message est parti dans le fil du sujet : la carte est consommée, comme après 💬.
                collectService.commit(userId, subjectId, card.id());
                processed++;
                if (outcome.reply() != null) {
                    replies.append(outcome.reply()).append('\n');
                }
            }
            if (outcome.reason() != null) {
                reason = outcome.reason();
                break; // occupé, plafond, interruption, échec : on n'enchaîne pas les cartes suivantes
            }
        }
        int left = batch.proposals().size() - processed;
        progress.subjects.put(subjectId, new SubjectStatus(name, subjectId, reason == null ? "FAIT" : "INCOMPLET",
                reason));
        log.info("VENTILATION_TEAMS sujet={} traitées={} restantes={} motif={}", subjectId, processed, left, reason);
        return new SubjectResult(batch, reason, replies.toString().strip(), cost, processed, left);
    }

    /** Les conversations laissées « à ranger » dans le terminal du poste. */
    private List<String> unfiled(UUID userId, UUID collectionId) {
        return proposals.findByUserIdAndCollectionIdOrderByPositionAsc(userId, collectionId).stream()
                .filter(p -> TeamsRoutingProposal.DECISION_UNFILED.equals(p.getDecision()))
                .map(TeamsRoutingProposal::getConversationLabel).toList();
    }

    /** Le compte rendu, sans appel au modèle : par sujet, arrivé / fait / vous attend ; puis « à ranger ». */
    static String report(List<SubjectResult> results, List<String> unfiled, BigDecimal costEur) {
        StringBuilder out = new StringBuilder("**Ventilation Teams — compte rendu** (")
                .append(results.size()).append(results.size() > 1 ? " sujets, " : " sujet, ")
                .append(costEur.setScale(2, RoundingMode.HALF_UP).toPlainString().replace('.', ',')).append(" €)\n");
        for (SubjectResult r : results) {
            Workspace s = r.batch().subject();
            int conversations = r.batch().proposals().size();
            int msgs = r.batch().proposals().stream().mapToInt(TeamsRoutingProposal::getMessageCount).sum();
            out.append("\n- [").append(s.getName()).append("](/atelier/").append(s.getId()).append(") — **arrivé** : ")
                    .append(conversations).append(conversations > 1 ? " conversations (" : " conversation (")
                    .append(String.join(", ", r.batch().proposals().stream()
                            .map(TeamsRoutingProposal::getConversationLabel).toList()))
                    .append("), ").append(msgs).append(msgs > 1 ? " messages" : " message").append(".");
            String done = done(r.reply());
            out.append(" **Fait** : ").append(done == null ? "rien" : done).append('.');
            List<String> waiting = new ArrayList<>();
            if (r.reason() != null) {
                waiting.add("INCOMPLET (" + r.reason() + ")");
            }
            if (r.left() > 0) {
                waiting.add(r.left() + (r.left() > 1 ? " cartes attendent dans le sujet" : " carte attend dans le sujet"));
            }
            if (asksQuestion(r.reply())) {
                waiting.add("une question de l'agent");
            }
            out.append(" **Vous attend** : ").append(waiting.isEmpty() ? "rien de signalé" : String.join(" ; ", waiting))
                    .append('.');
        }
        if (!unfiled.isEmpty()) {
            out.append("\n\n**À ranger, ici** : ").append(String.join(", ", unfiled)).append(" (cartes en attente).");
        }
        return out.toString();
    }

    /** Ce que l'agent a fait : son bloc « essentiel », sinon le début de sa réponse. */
    static String done(String reply) {
        if (reply == null || reply.isBlank()) {
            return null;
        }
        Matcher m = ESSENTIEL.matcher(reply);
        String text = m.find() ? m.group(1) : reply;
        text = text.replaceAll("\\s+", " ").strip();
        while (text.endsWith(".")) {
            text = text.substring(0, text.length() - 1);
        }
        return text.length() > DONE_CHARS ? text.substring(0, DONE_CHARS).strip() + "…" : text;
    }

    /** La réponse se termine sur une question au PO. */
    static boolean asksQuestion(String reply) {
        if (reply == null || reply.isBlank()) {
            return false;
        }
        String tail = reply.strip();
        tail = tail.substring(Math.max(0, tail.length() - 400));
        return tail.contains("?");
    }

    /** Pose le compte rendu dans le fil du terminal du poste (message de l'assistant). Best-effort. */
    private void post(UUID userId, UUID centralId, String text) {
        try {
            messages.save(AtelierMessage.builder().workspaceId(centralId).userId(userId).role("ASSISTANT")
                    .content(text).build());
        } catch (RuntimeException e) {
            log.warn("Ventilation Teams : compte rendu non écrit ({})", e.getClass().getSimpleName());
        }
    }

    private static ProcessView view(Progress p) {
        synchronized (p.subjects) {
            return new ProcessView(p.running, List.copyOf(p.subjects.values()), p.costEur, p.report);
        }
    }

    /** L'état d'un traitement fini se garde 24 h. */
    private void purgeOld() {
        Instant limit = Instant.now().minusSeconds(24 * 3600);
        states.entrySet().removeIf(e -> !e.getValue().running && e.getValue().startedAt.isBefore(limit));
    }

    private static java.util.concurrent.ThreadFactory daemon(String name) {
        java.util.concurrent.atomic.AtomicInteger n = new java.util.concurrent.atomic.AtomicInteger();
        return r -> {
            Thread t = new Thread(r, name + "-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        };
    }
}
