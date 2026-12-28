package fr.claudegateway.reunion;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import fr.claudegateway.agent.AgentCallShape;
import fr.claudegateway.agent.AgentMessage;
import fr.claudegateway.agent.AgentReasoning;
import fr.claudegateway.agent.AgentTurn;
import fr.claudegateway.agent.AgentTurnRequest;
import fr.claudegateway.agent.AiAgentProvider;
import fr.claudegateway.agent.AgentContextPolicy;
import fr.claudegateway.agent.AgentTurnMode;
import fr.claudegateway.byok.ByokKeyService;
import fr.claudegateway.quota.ProviderCostCalculator;
import fr.claudegateway.quota.ProviderPricingProperties;
import fr.claudegateway.quota.TurnCost;
import fr.claudegateway.quota.TurnTokens;
import fr.claudegateway.quota.UsageLedgerService;
import fr.claudegateway.reunion.ReunionDtos.AnswerView;
import fr.claudegateway.reunion.ReunionDtos.SourceView;
import fr.claudegateway.reunion.ReunionExceptions.InvalidReunionRequestException;
import fr.claudegateway.reunion.ReunionExceptions.ReunionAnswerException;
import fr.claudegateway.reunion.ReunionSources.Kind;
import fr.claudegateway.reunion.ReunionSources.Source;
import jakarta.annotation.PreDestroy;

/**
 * <b>La réponse en réunion</b> (F-306 / SF-306-02) : une question, une réponse écrite et courte tirée des fiches, par
 * {@link AiAgentProvider}. Sans outil : le modèle ne peut lire que ce que le message porte. Ce qui affaiblit une
 * réponse (fiche ancienne, repli STATE.md, nombre introuvable, réponse sans date) est dit par la passerelle, sans
 * dépendre du modèle.
 */
@Service
public class ReunionAnswerService {

    private static final Logger log = LoggerFactory.getLogger(ReunionAnswerService.class);

    static final int MAX_QUESTION = 1_000;
    /** La réponse (400 jetons, cadrage D5) plus la place de la réflexion, qui compte dans le même plafond. */
    static final int MAX_TOKENS = 400 + 4_000;

    private final ReunionSources sources;
    private final AiAgentProvider provider;
    private final ByokKeyService byokKeys;
    private final UsageLedgerService ledger;
    private final ProviderCostCalculator calculator;
    private final ProviderPricingProperties pricing;
    private final ReunionProperties properties;
    private final Clock clock;
    private final ExecutorService calls = Executors.newVirtualThreadPerTaskExecutor();

    public ReunionAnswerService(ReunionSources sources, AiAgentProvider provider, ByokKeyService byokKeys,
            UsageLedgerService ledger, ProviderCostCalculator calculator, ProviderPricingProperties pricing,
            ReunionProperties properties, Clock clock) {
        this.sources = sources;
        this.provider = provider;
        this.byokKeys = byokKeys;
        this.ledger = ledger;
        this.calculator = calculator;
        this.pricing = pricing;
        this.properties = properties;
        this.clock = clock;
    }

    /** Répond à {@code question} à partir des fiches des sujets donnés (aucun ⇒ tous ceux qui ont une fiche). */
    public AnswerView ask(UUID userId, String question, List<UUID> workspaceIds) {
        String asked = question == null ? "" : question.strip();
        if (asked.isEmpty()) {
            throw new InvalidReunionRequestException("Écrivez votre question.");
        }
        if (asked.length() > MAX_QUESTION) {
            throw new InvalidReunionRequestException("Question trop longue (1 000 caractères au plus).");
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        List<Source> all = sources.of(userId, workspaceIds);
        List<Source> readable = all.stream().filter(source -> source.kind() != Kind.AUCUNE).toList();
        List<String> notices = sourceNotices(all);
        if (readable.isEmpty()) {
            return new AnswerView(ReunionPrompt.NOT_IN_BRIEF + ". Aucune fiche n'est prête pour ces sujets.", false, now,
                    views(all), notices, BigDecimal.ZERO, 0L);
        }
        String message = ReunionPrompt.message(now, readable, asked);
        String apiKey = byokKeys.resolveActiveApiKey(userId).orElse(null);
        long started = System.nanoTime();
        AgentTurn turn = call(userId, readable, new AgentTurnRequest(properties.model(), ReunionPrompt.SYSTEM,
                List.of(AgentMessage.userText(message)), List.of(), apiKey,
                new AgentReasoning(true, properties.effort()), AgentContextPolicy.none(), AgentTurnMode.ACT,
                new AgentCallShape(MAX_TOKENS, false, false, false)));
        long durationMs = (System.nanoTime() - started) / 1_000_000L;
        String answer = turn.text() == null ? "" : turn.text().strip();
        if (turn.refused() || answer.isEmpty()) {
            throw ReunionAnswerException.failed();
        }
        boolean found = !AnswerCheck.missing(answer);
        notices.addAll(answerNotices(turn, answer, found,
                found ? message.substring(0, message.length() - asked.length()) : message));
        log.info("Réponse en réunion : {} ms, sources={}, trouvée={}, avertissements={}, sortie={} jetons", durationMs,
                readable.size(), found, notices.size(), turn.outputTokens());
        return new AnswerView(answer, found, now, views(all), List.copyOf(notices),
                apiKey == null ? costEur(turn) : null, durationMs);
    }

    /** L'appel, borné par le délai. Un appel abandonné se termine en arrière-plan, et reste compté. */
    private AgentTurn call(UUID userId, List<Source> readable, AgentTurnRequest request) {
        CompletableFuture<AgentTurn> pending = CompletableFuture.supplyAsync(() -> {
            AgentTurn turn = provider.nextTurn(request);
            if (turn != null && request.apiKey() == null) {
                // Un seul sujet : la dépense lui revient. Plusieurs : elle n'appartient à aucun.
                ledger.recordAnnex(userId, readable.size() == 1 ? readable.get(0).workspaceId() : null,
                        servedModel(turn), turn.inputTokens(), turn.outputTokens(), turn.cacheReadTokens(),
                        turn.cacheWriteTokens());
            }
            return turn;
        }, calls);
        try {
            AgentTurn turn = pending.get(properties.timeout().toMillis(), TimeUnit.MILLISECONDS);
            if (turn == null) {
                throw ReunionAnswerException.failed();
            }
            return turn;
        } catch (TimeoutException e) {
            log.warn("Réponse en réunion : délai de {} dépassé", properties.timeout());
            throw ReunionAnswerException.timeout();
        } catch (ExecutionException e) {
            // Ni message du fournisseur ni contenu : ils peuvent porter ce qui a été envoyé.
            log.warn("Réponse en réunion : appel en échec ({})", e.getCause().getClass().getSimpleName());
            throw ReunionAnswerException.failed();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw ReunionAnswerException.failed();
        }
    }

    /** Ce que chaque source a de faible, dit même si le modèle l'omet. */
    private static List<String> sourceNotices(List<Source> all) {
        List<String> notices = new ArrayList<>();
        for (Source source : all) {
            String name = "« " + source.subjectName() + " » : ";
            if (source.kind() == Kind.AUCUNE) {
                notices.add(name + "ni fiche ni STATE.md, rien n'a pu être lu.");
            } else if (source.kind() == Kind.STATE) {
                notices.add(name + "pas de fiche, réponse d'après STATE.md lu le " + ReunionPrompt.stamp(source.at())
                        + (source.cut() ? " (début seulement)." : "."));
            } else if (!source.ofToday()) {
                notices.add(name + "fiche du " + ReunionPrompt.stamp(source.at()) + ", pas d'aujourd'hui.");
            }
        }
        return notices;
    }

    /** @param read ce que la réponse peut citer : les sources, et la question seulement quand elle dit « Pas dans la fiche » */
    private static List<String> answerNotices(AgentTurn turn, String answer, boolean found, String read) {
        List<String> notices = new ArrayList<>();
        List<String> unknown = AnswerCheck.unknownNumbers(answer, read);
        if (!unknown.isEmpty()) {
            notices.add("À vérifier : « " + String.join(" », « ", unknown) + " » ne figure pas dans les fiches.");
        }
        if (found && !AnswerCheck.dated(answer)) {
            notices.add("Réponse sans date : vérifiez dans la fiche avant de l'affirmer.");
        }
        if (turn.truncated()) {
            notices.add("Réponse coupée : ouvrez la fiche pour la suite.");
        }
        return notices;
    }

    private static List<SourceView> views(List<Source> all) {
        return all.stream().map(source -> new SourceView(source.workspaceId(), source.subjectName(),
                source.kind().name(), source.at(), source.ofToday())).toList();
    }

    private String servedModel(AgentTurn turn) {
        return turn.servedModel() == null ? properties.model() : turn.servedModel();
    }

    /** En euros, au dixième de centime : une réponse coûte moins d'un centime. {@code null} : coût non établi. */
    private BigDecimal costEur(AgentTurn turn) {
        TurnCost cost = calculator.calculate(new TurnTokens(turn.fullPriceInputTokens(), turn.outputTokens(),
                turn.cacheReadTokens(), turn.cacheWriteTokens()), servedModel(turn));
        return cost == null || cost.amountUsd() == null ? null
                : cost.amountUsd().multiply(pricing.usdToEur()).setScale(3, RoundingMode.HALF_UP);
    }

    @PreDestroy
    void stop() {
        calls.shutdown();
    }
}
