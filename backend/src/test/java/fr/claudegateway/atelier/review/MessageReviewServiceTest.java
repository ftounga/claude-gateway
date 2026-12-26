package fr.claudegateway.atelier.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import fr.claudegateway.ai.AIProvider;
import fr.claudegateway.ai.AIProviderException;
import fr.claudegateway.ai.ChatCompletionRequest;
import fr.claudegateway.ai.ChatCompletionResult;
import fr.claudegateway.atelier.AtelierMessage;
import fr.claudegateway.atelier.AtelierMessageRepository;
import fr.claudegateway.atelier.AtelierProperties;
import fr.claudegateway.atelier.AtelierToolTrace;
import fr.claudegateway.byok.ByokKeyService;
import fr.claudegateway.quota.ProviderCostCalculator;
import fr.claudegateway.quota.TurnCost;
import fr.claudegateway.quota.UsageLedgerService;

/** F-313 / SF-313-01 — le relecteur : verdict rangé, « non relu » et ses causes, coût, preuves de l'instant seulement. */
class MessageReviewServiceTest {

    private static final Instant AT = Instant.parse("2026-01-10T10:00:00Z");
    private static final String REPLY = "Voici le point.\n\n```message\nÀ : Paul\nIl reste 7 sites à migrer.\n```\n\n"
            + "Je n'ai pas relu le dernier site.";
    private static final String CONTRADICTED = "===VERDICT===\n{\"constats\":[{\"nature\":\"CONTREDIT\","
            + "\"passage\":\"7 sites\",\"preuve\":\"total : 9 sites\",\"source\":\"P1\",\"explication\":\"Neuf.\"}]}";

    private final UUID userId = UUID.randomUUID();
    private final UUID workspaceId = UUID.randomUUID();
    private final UUID messageId = UUID.randomUUID();
    private final AtelierMessageRepository messages = mock(AtelierMessageRepository.class);
    private final MessageReviewRepository reviews = mock(MessageReviewRepository.class);
    private final AIProvider provider = mock(AIProvider.class);
    private final ByokKeyService byok = mock(ByokKeyService.class);
    private final UsageLedgerService ledger = mock(UsageLedgerService.class);
    private final ProviderCostCalculator costs = mock(ProviderCostCalculator.class);
    /** Le dernier état de chaque ligne, par rang de bloc. */
    private final Map<Integer, MessageReview> rows = new TreeMap<>();

    @BeforeEach
    void setUp() {
        when(reviews.save(any(MessageReview.class))).thenAnswer(call -> {
            MessageReview row = call.getArgument(0);
            rows.put(row.getBlockIndex(), row);
            return row;
        });
        when(byok.resolveActiveApiKey(userId)).thenReturn(Optional.empty());
        when(costs.calculate(any(), any())).thenReturn(new TurnCost(new BigDecimal("0.120000"),
                TurnCost.Source.CALCULATED, "modele-forge", "v", false));
        when(messages.findTop200ByWorkspaceIdAndUserIdAndCreatedAtLessThanEqualOrderByCreatedAtDesc(any(), any(),
                any())).thenReturn(List.of());
    }

    private MessageReviewService service(Boolean enabled, String model, ExecutorService executor) {
        return new MessageReviewService(messages, reviews, provider, byok, ledger, costs,
                new MessageReviewProperties(enabled, null, model, null, null, null),
                new AtelierProperties(null, null, null, null, null, null, null, "modele-forge", null, null, null, null,
                        true),
                Clock.fixed(AT.plusSeconds(5), ZoneOffset.UTC), executor);
    }

    private void answers(String content, boolean truncated) {
        when(provider.complete(any())).thenReturn(new ChatCompletionResult(content, "modele-servi", 1_000, 200, 0, 0,
                truncated));
    }

    private AtelierMessage reply(String content) {
        return AtelierMessage.builder().id(messageId).workspaceId(workspaceId).userId(userId).role("ASSISTANT")
                .content(content).createdAt(OffsetDateTime.ofInstant(AT, ZoneOffset.UTC)).build();
    }

    private static List<AtelierToolTrace.Step> steps(String tool, String result) {
        return List.of(new AtelierToolTrace.Step("", List.of(new AtelierToolTrace.Call("t", tool, null, result,
                false))));
    }

    private void review(String content, List<AtelierToolTrace.Step> steps) {
        service(true, null, new Direct()).reviewAfterTurn(userId, workspaceId, reply(content), steps);
    }

    private ChatCompletionRequest sent() {
        ArgumentCaptor<ChatCompletionRequest> request = ArgumentCaptor.forClass(ChatCompletionRequest.class);
        verify(provider).complete(request.capture());
        return request.getValue();
    }

    @Test
    @DisplayName("un constat : ligne RELU, verdict, coût sur la ligne et au journal, modèle de la Forge par défaut")
    void nominal() {
        answers(CONTRADICTED, false);

        review(REPLY, steps("bash", "total : 9 sites"));

        MessageReview row = rows.get(0);
        assertThat(row.getStatus()).isEqualTo(MessageReview.Status.RELU);
        assertThat(row.getVerdict()).isEqualTo(ReviewVerdict.Nature.CONTREDIT);
        assertThat(row.getFindingsCount()).isEqualTo(1);
        assertThat(row.getMode()).isEqualTo(MessageReviewProperties.Mode.OBSERVATION);
        assertThat(row.getPromptVersion()).isEqualTo(ReviewPrompt.VERSION);
        assertThat(row.getProviderCostUsd()).isEqualByComparingTo("0.12");
        assertThat(row.getFinishedAt()).isNotNull();
        verify(ledger).recordAnnex(userId, workspaceId, "modele-servi", 1_000, 200, 0, 0);
        assertThat(sent().model()).isEqualTo("modele-forge");
        assertThat(sent().messages().get(0).content()).contains("7 sites à migrer").contains("total : 9 sites")
                .contains("Je n'ai pas relu le dernier site.");
    }

    @Test
    @DisplayName("deux blocs : deux lignes, un appel chacun")
    void onePerBlock() {
        answers("===VERDICT===\n{\"constats\":[]}", false);

        review(REPLY + "\n```mail\nObjet : Suite\nBonjour\n```", steps("bash", "total : 9 sites"));

        assertThat(rows).hasSize(2);
        assertThat(rows.values()).allSatisfy(row -> assertThat(row.getVerdict())
                .isEqualTo(ReviewVerdict.Nature.RIEN));
        verify(provider, org.mockito.Mockito.times(2)).complete(any());
    }

    @Test
    @DisplayName("preuves : jamais postérieures, jamais trop vieilles, jamais une écriture de l'agent ; lecture isolée")
    void onlyEvidenceOfTheInstant() {
        answers("===VERDICT===\n{\"constats\":[]}", false);
        when(messages.findTop200ByWorkspaceIdAndUserIdAndCreatedAtLessThanEqualOrderByCreatedAtDesc(eq(workspaceId),
                eq(userId), any())).thenReturn(List.of(
                        user("sites PLUSTARD", 60), user("sites DITAVANT", -600), user("sites TROPVIEUX", -300_000)));

        review(REPLY, List.of(steps("bash", "sites LECTURE").get(0), steps("write_file", "sites ECRITURE").get(0)));

        assertThat(sent().messages().get(0).content()).contains("LECTURE").contains("DITAVANT")
                .doesNotContain("PLUSTARD").doesNotContain("TROPVIEUX").doesNotContain("ECRITURE");
    }

    private AtelierMessage user(String text, long seconds) {
        return AtelierMessage.builder().id(UUID.randomUUID()).role("USER").content(text)
                .createdAt(OffsetDateTime.ofInstant(AT.plusSeconds(seconds), ZoneOffset.UTC)).build();
    }

    @Test
    @DisplayName("fournisseur en échec : NON_RELU / PANNE, rien au journal du coût")
    void providerDown() {
        when(provider.complete(any())).thenThrow(new AIProviderException("x"));

        review(REPLY, steps("bash", "total : 9 sites"));

        assertNotReviewed(MessageReview.Reason.PANNE);
        verifyNoInteractions(ledger);
    }

    @Test
    @DisplayName("réponse coupée ou illisible : NON_RELU, coût compté quand même")
    void unusableAnswers() {
        answers(CONTRADICTED, true);
        review(REPLY, steps("bash", "total : 9 sites"));
        assertNotReviewed(MessageReview.Reason.TRONQUE);

        answers("Rien à dire.", false);
        review(REPLY, steps("bash", "total : 9 sites"));
        assertNotReviewed(MessageReview.Reason.ILLISIBLE);
        verify(ledger, org.mockito.Mockito.times(2)).recordAnnex(any(), any(), anyString(), anyLong(), anyLong(),
                anyLong(), anyLong());
    }

    @Test
    @DisplayName("ni preuve ni texte autour : NON_RELU / SANS_PREUVE, aucun appel")
    void nothingToCompare() {
        review("```message\nBonjour\n```", List.of());

        assertNotReviewed(MessageReview.Reason.SANS_PREUVE);
        verifyNoInteractions(provider);
    }

    @Test
    @DisplayName("file pleine : NON_RELU / FILE_PLEINE, sans exception")
    void queueFull() {
        ExecutorService full = mock(ExecutorService.class);
        org.mockito.Mockito.doThrow(new RejectedExecutionException()).when(full).execute(any());

        service(true, null, full).reviewAfterTurn(userId, workspaceId, reply(REPLY), List.of());

        assertNotReviewed(MessageReview.Reason.FILE_PLEINE);
    }

    @Test
    @DisplayName("BYOK : la clé de l'utilisateur sert, rien n'est compté")
    void byok() {
        when(byok.resolveActiveApiKey(userId)).thenReturn(Optional.of("cle-test"));
        answers(CONTRADICTED, false);

        review(REPLY, steps("bash", "total : 9 sites"));

        assertThat(sent().apiKey()).isEqualTo("cle-test");
        assertThat(rows.get(0).getProviderCostUsd()).isNull();
        verifyNoInteractions(ledger);
    }

    @Test
    @DisplayName("coupe-circuit, ou réponse sans bloc : aucun appel, aucune ligne")
    void silent() {
        service(false, null, new Direct()).reviewAfterTurn(userId, workspaceId, reply(REPLY), List.of());
        review("Pas de message ici.", List.of());

        assertThat(rows).isEmpty();
        verify(provider, never()).complete(any());
    }

    @Test
    @DisplayName("le modèle configuré l'emporte")
    void configuredModel() {
        answers(CONTRADICTED, false);
        service(true, "autre-modele", new Direct()).reviewAfterTurn(userId, workspaceId, reply(REPLY),
                steps("bash", "total : 9 sites"));

        assertThat(sent().model()).isEqualTo("autre-modele");
    }

    @Test
    @DisplayName("base en panne : aucune exception ne remonte au tour")
    void databaseDown() {
        when(reviews.save(any())).thenThrow(new IllegalStateException("base"));

        assertThatCode(() -> review(REPLY, List.of())).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("le bandeau F-304 et les blocs ne passent pas pour une réserve de l'agent")
    void theGatewayBannerIsNotAReserve() {
        String content = "Point.\n\n```message\nBonjour\n```\n\n---\n**Non vérifié — contrôle des faits** : rien n'a relu\n"
                + "- Message : heure « 14:00 »\n\nSuite de l'agent.";

        assertThat(MessageReviewService.restOf(content)).contains("Point.").contains("Suite de l'agent.")
                .doesNotContain("Non vérifié").doesNotContain("14:00").doesNotContain("Bonjour");
        assertThat(MessageReviewService.restOf("```message\nBonjour\n```")).isEmpty();
    }

    @Test
    @DisplayName("réglages aberrants : défauts, et jamais ACTIF par erreur")
    void properties() {
        MessageReviewProperties odd = new MessageReviewProperties(null, "actifs", " ", 1, 1, 0);
        assertThat(odd.modeValue()).isEqualTo(MessageReviewProperties.Mode.OBSERVATION);
        assertThat(odd.enabled()).isTrue();
        assertThat(odd.model()).isNull();
        assertThat(odd.maxTokens()).isEqualTo(MessageReviewProperties.DEFAULT_MAX_TOKENS);
        assertThat(odd.maxEvidenceChars()).isEqualTo(MessageReviewProperties.DEFAULT_MAX_EVIDENCE_CHARS);
        assertThat(odd.evidenceHours()).isEqualTo(MessageReviewProperties.DEFAULT_EVIDENCE_HOURS);
        assertThat(new MessageReviewProperties(true, "actif", null, null, null, null).modeValue())
                .isEqualTo(MessageReviewProperties.Mode.ACTIF);
    }

    private void assertNotReviewed(MessageReview.Reason reason) {
        assertThat(rows.get(0).getStatus()).isEqualTo(MessageReview.Status.NON_RELU);
        assertThat(rows.get(0).getReason()).isEqualTo(reason);
        assertThat(rows.get(0).getVerdict()).isNull();
    }

    /** Exécute sur place : le test ne dépend d'aucun fil. */
    static final class Direct extends AbstractExecutorService {
        @Override public void execute(Runnable command) {
            command.run();
        }

        @Override public void shutdown() {
        }

        @Override public List<Runnable> shutdownNow() {
            return List.of();
        }

        @Override public boolean isShutdown() {
            return false;
        }

        @Override public boolean isTerminated() {
            return false;
        }

        @Override public boolean awaitTermination(long timeout, TimeUnit unit) {
            return true;
        }
    }
}
