package fr.claudegateway.atelier.review;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import fr.claudegateway.ai.AIProvider;
import fr.claudegateway.ai.ChatCompletionRequest;
import fr.claudegateway.ai.ChatCompletionResult;
import fr.claudegateway.ai.ChatMessage;
import fr.claudegateway.ai.ChatRole;
import fr.claudegateway.atelier.AtelierMessage;
import fr.claudegateway.atelier.AtelierMessageRepository;
import fr.claudegateway.atelier.AtelierProperties;
import fr.claudegateway.atelier.AtelierToolTrace;
import fr.claudegateway.atelier.sends.MessageBlocks;
import fr.claudegateway.byok.ByokKeyService;
import fr.claudegateway.quota.ProviderCostCalculator;
import fr.claudegateway.quota.UsageLedgerService;

/**
 * <b>Le relecteur indépendant</b> (F-313 / SF-313-01) : après l'enregistrement d'une réponse, un appel de modèle séparé
 * relit chaque bloc message/mail avec les seules preuves disponibles à cet instant, et enregistre son constat.
 *
 * <p><b>Il ne pèse pas sur le tour.</b> {@link #reviewAfterTurn} rend la main aussitôt et ne lève jamais. Un échec
 * laisse le message intact et s'inscrit {@code NON_RELU} avec sa cause : ne pas savoir n'est pas « rien à signaler ».</p>
 *
 * <p><b>Aucune preuve postérieure</b> : l'historique est borné par l'instant d'enregistrement de la réponse.</p>
 *
 * <p><b>Isolation</b> : le terminal est celui du tour, l'historique est relu par {@code (workspace_id, user_id)}.
 * <b>Rien de ce qui est relu n'est journalisé.</b></p>
 */
@Service
public class MessageReviewService {

    private static final Logger log = LoggerFactory.getLogger(MessageReviewService.class);
    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    static final int MAX_BLOCKS = 8;
    static final String USER_SOURCE = "parole de l'utilisateur";

    /** Ce que l'agent vient d'écrire, ou ses propres anciennes paroles : jamais une preuve. */
    private static final Set<String> NOT_EVIDENCE = Set.of("recall", "set_plan", "write_file", "edit_file",
            "multi_edit");

    /** Les blocs clôturés de la réponse : le message relu est déjà donné à part. */
    private static final Pattern FENCES = Pattern.compile("(?s)(^|\\n)(`{3,})[^\\n]*\\n.*?\\n\\2[ \\t]*(?=\\n|\\z)");
    /** Le bandeau posé par la passerelle (F-304) : il n'est pas une réserve de l'agent. */
    private static final Pattern FACT_BANNER = Pattern.compile(
            "\\n+---\\n\\*\\*Non vérifié — contrôle des faits\\*\\*[^\\n]*(?:\\n- [^\\n]*)*");

    private final AtelierMessageRepository messages;
    private final MessageReviewRepository reviews;
    private final AIProvider provider;
    private final ByokKeyService byokKeys;
    private final UsageLedgerService ledger;
    private final ProviderCostCalculator costs;
    private final MessageReviewProperties properties;
    private final AtelierProperties atelier;
    private final Clock clock;
    private final ExecutorService executor;

    public MessageReviewService(AtelierMessageRepository messages, MessageReviewRepository reviews,
            AIProvider provider, ByokKeyService byokKeys, UsageLedgerService ledger, ProviderCostCalculator costs,
            MessageReviewProperties properties, AtelierProperties atelier, Clock clock,
            @Qualifier(MessageReviewConfig.EXECUTOR) ExecutorService executor) {
        this.messages = messages;
        this.reviews = reviews;
        this.provider = provider;
        this.byokKeys = byokKeys;
        this.ledger = ledger;
        this.costs = costs;
        this.properties = properties;
        this.atelier = atelier;
        this.clock = clock;
        this.executor = executor;
    }

    /**
     * Lance la relecture des blocs de {@code reply}. Rend la main aussitôt, ne lève jamais.
     *
     * @param reply la réponse, déjà enregistrée
     * @param steps les appels d'outils de l'échange qui l'a produite
     */
    public void reviewAfterTurn(UUID userId, UUID workspaceId, AtelierMessage reply,
            List<AtelierToolTrace.Step> steps) {
        try {
            if (!Boolean.TRUE.equals(properties.enabled()) || reply == null || reply.getId() == null
                    || reply.getContent() == null || !reply.getContent().contains("```")) {
                return;
            }
            List<MessageBlocks.Block> blocks = MessageBlocks.parse(reply.getContent());
            if (blocks.isEmpty()) {
                return;
            }
            Job job = new Job(userId, workspaceId, reply.getId(), reply.getContent(),
                    reply.getCreatedAt() == null ? clock.instant() : reply.getCreatedAt().toInstant(),
                    steps == null ? List.of() : List.copyOf(steps));
            List<MessageBlocks.Block> bounded = blocks.subList(0, Math.min(MAX_BLOCKS, blocks.size()));
            try {
                executor.execute(() -> prepare(job, bounded));
            } catch (RejectedExecutionException full) {
                bounded.forEach(block -> notReviewed(open(job, block), MessageReview.Reason.FILE_PLEINE));
            }
        } catch (RuntimeException ex) {
            log.warn("Relecture d'un message non lancée ({})", ex.getClass().getSimpleName());
        }
    }

    private record Job(UUID userId, UUID workspaceId, UUID messageId, String content, Instant at,
            List<AtelierToolTrace.Step> steps) {
    }

    // -------------------------------------------------------------- sur les fils du relecteur

    private void prepare(Job job, List<MessageBlocks.Block> blocks) {
        List<MessageReview> rows = new ArrayList<>();
        try {
            for (MessageBlocks.Block block : blocks) {
                rows.add(open(job, block));
            }
            List<ReviewDossier.Piece> evidence = evidence(job);
            String rest = restOf(job.content());
            for (int i = 0; i < blocks.size(); i++) {
                MessageReview row = rows.get(i);
                MessageBlocks.Block block = blocks.get(i);
                try {
                    executor.execute(() -> review(job, row, block, evidence, rest));
                } catch (RejectedExecutionException full) {
                    notReviewed(row, MessageReview.Reason.FILE_PLEINE);
                }
            }
        } catch (RuntimeException ex) {
            // Message supprimé entre-temps, base en panne : le message n'en souffre pas.
            log.warn("Relecture d'un message non préparée ({})", ex.getClass().getSimpleName());
            rows.stream().filter(row -> row.getStatus() == MessageReview.Status.EN_COURS)
                    .forEach(row -> notReviewed(row, MessageReview.Reason.PANNE));
        }
    }

    private void review(Job job, MessageReview row, MessageBlocks.Block block, List<ReviewDossier.Piece> evidence,
            String rest) {
        Instant started = clock.instant();
        try {
            String message = textOf(block);
            ReviewDossier.Dossier dossier = ReviewDossier.of(message, evidence, properties.maxEvidenceChars());
            row.setEvidencePieces(dossier.pieces());
            row.setEvidenceChars(dossier.text().length());
            row.setEvidenceCut(dossier.cut());
            if (dossier.pieces() == 0 && rest.isBlank()) {
                notReviewed(row, MessageReview.Reason.SANS_PREUVE);
                return;
            }
            String apiKey = byokKeys.resolveActiveApiKey(job.userId()).orElse(null);
            String model = properties.model() == null ? atelier.model() : properties.model();
            row.setModel(model);
            ChatCompletionResult result = provider.complete(new ChatCompletionRequest(model,
                    List.of(new ChatMessage(ChatRole.USER, ReviewPrompt.user(message, dossier, rest, job.at()))),
                    List.of(), apiKey, ReviewPrompt.SYSTEM, properties.maxTokens()));
            count(job, row, result, apiKey != null);
            row.setDurationMs(Duration.between(started, clock.instant()).toMillis());
            if (result.truncated()) {
                notReviewed(row, MessageReview.Reason.TRONQUE);
                return;
            }
            ReviewVerdict verdict = ReviewVerdict.parse(result.content(), message, dossier.text(), rest);
            if (!verdict.readable()) {
                notReviewed(row, MessageReview.Reason.ILLISIBLE);
                return;
            }
            row.setStatus(MessageReview.Status.RELU);
            row.setVerdict(verdict.worst());
            row.setFindings(verdict.findingsJson());
            row.setFindingsCount(verdict.findings().size());
            row.setDiscardedCount(verdict.discarded());
            row.setFinishedAt(now());
            reviews.save(row);
        } catch (RuntimeException ex) {
            // Le motif n'est pas journalisé : il peut porter ce qui a été soumis.
            log.warn("Relecture d'un message en échec ({})", ex.getClass().getSimpleName());
            if (row.getDurationMs() == null) {
                row.setDurationMs(Duration.between(started, clock.instant()).toMillis());
            }
            notReviewed(row, MessageReview.Reason.PANNE);
        }
    }

    /** Le coût sur la ligne et dans {@code usage_turns}. En BYOK, l'utilisateur paie son fournisseur : rien ici. */
    private void count(Job job, MessageReview row, ChatCompletionResult result, boolean byok) {
        String served = result.model() == null ? row.getModel() : result.model();
        row.setModel(served != null && served.length() > 64 ? served.substring(0, 64) : served);
        row.setInputTokens(result.inputTokens());
        row.setOutputTokens(result.outputTokens());
        if (!byok) {
            row.setProviderCostUsd(costs.calculate(result.turnTokens(), served).amountUsd());
            ledger.recordAnnex(job.userId(), job.workspaceId(), served, result.inputTokens(), result.outputTokens(),
                    result.cacheReadTokens(), result.cacheWriteTokens());
        }
    }

    /** Les preuves de l'instant : l'échange en cours, puis la fenêtre qui précède, de la plus ancienne à la plus récente. */
    private List<ReviewDossier.Piece> evidence(Job job) {
        List<ReviewDossier.Piece> pieces = new ArrayList<>();
        List<AtelierMessage> recent = new ArrayList<>(messages
                .findTop200ByWorkspaceIdAndUserIdAndCreatedAtLessThanEqualOrderByCreatedAtDesc(job.workspaceId(),
                        job.userId(), OffsetDateTime.ofInstant(job.at(), PARIS)));
        java.util.Collections.reverse(recent);
        Instant since = job.at().minus(Duration.ofHours(properties.evidenceHours()));
        for (AtelierMessage message : recent) {
            Instant at = message.getCreatedAt() == null ? null : message.getCreatedAt().toInstant();
            if (at == null || at.isAfter(job.at()) || at.isBefore(since) || job.messageId().equals(message.getId())) {
                continue;
            }
            if ("USER".equals(message.getRole())) {
                if (message.getContent() != null && !message.getContent().isBlank()) {
                    pieces.add(new ReviewDossier.Piece(USER_SOURCE, at, null, message.getContent(), false, false));
                }
            } else if ("ASSISTANT".equals(message.getRole()) && message.getToolTrace() != null) {
                addCalls(pieces, AtelierToolTrace.fromJson(message.getToolTrace()).steps(), at, false);
            }
        }
        addCalls(pieces, job.steps(), job.at(), true);
        return pieces;
    }

    private static void addCalls(List<ReviewDossier.Piece> pieces, List<AtelierToolTrace.Step> steps, Instant at,
            boolean currentTurn) {
        for (AtelierToolTrace.Step step : steps == null ? List.<AtelierToolTrace.Step>of() : steps) {
            for (AtelierToolTrace.Call call : step.calls() == null ? List.<AtelierToolTrace.Call>of()
                    : step.calls()) {
                if (call.result() == null || call.result().isBlank()
                        || call.name() != null && NOT_EVIDENCE.contains(call.name())) {
                    continue;
                }
                pieces.add(new ReviewDossier.Piece(call.name() == null ? "outil" : call.name(), at,
                        call.input() == null ? null : call.input().toString(), call.result(), call.error(),
                        currentTurn));
            }
        }
    }

    // -------------------------------------------------------------- textes

    static String textOf(MessageBlocks.Block block) {
        StringBuilder text = new StringBuilder();
        if (block.recipient() != null) {
            text.append("À : ").append(block.recipient()).append('\n');
        }
        if (block.subject() != null) {
            text.append("Objet : ").append(block.subject()).append('\n');
        }
        return text.append(block.body()).toString();
    }

    /** La réponse sans ses blocs clôturés ni le bandeau de la passerelle. */
    static String restOf(String content) {
        String prose = FENCES.matcher(content).replaceAll("$1[bloc]");
        prose = FACT_BANNER.matcher(prose).replaceAll("");
        return prose.replace("[bloc]", "").isBlank() ? "" : prose.strip();
    }

    // -------------------------------------------------------------- lignes

    private MessageReview open(Job job, MessageBlocks.Block block) {
        return reviews.save(MessageReview.builder().userId(job.userId()).workspaceId(job.workspaceId())
                .messageId(job.messageId()).blockIndex(block.index()).status(MessageReview.Status.EN_COURS)
                .mode(properties.modeValue()).promptVersion(ReviewPrompt.VERSION).createdAt(now()).build());
    }

    private void notReviewed(MessageReview row, MessageReview.Reason reason) {
        try {
            row.setStatus(MessageReview.Status.NON_RELU);
            row.setReason(reason);
            row.setFinishedAt(now());
            reviews.save(row);
        } catch (RuntimeException ex) {
            log.warn("État « non relu » non enregistré ({})", ex.getClass().getSimpleName());
        }
    }

    private OffsetDateTime now() {
        return OffsetDateTime.ofInstant(clock.instant(), PARIS);
    }
}
