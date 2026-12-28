package fr.claudegateway.atelier.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import fr.claudegateway.ai.AIProvider;
import fr.claudegateway.ai.ChatCompletionRequest;
import fr.claudegateway.ai.ChatCompletionResult;
import fr.claudegateway.atelier.AtelierMessage;
import fr.claudegateway.atelier.AtelierMessageRepository;
import fr.claudegateway.atelier.AtelierProperties;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.WorkspaceService;
import fr.claudegateway.atelier.WorkspaceSource;
import fr.claudegateway.auth.JwtService;
import fr.claudegateway.billing.PlanCode;
import fr.claudegateway.billing.Subscription;
import fr.claudegateway.billing.SubscriptionRepository;
import fr.claudegateway.billing.SubscriptionStatus;
import fr.claudegateway.byok.ByokKeyService;
import fr.claudegateway.quota.ProviderCostCalculator;
import fr.claudegateway.quota.UsageLedgerService;
import fr.claudegateway.quota.UsageTurn;
import fr.claudegateway.quota.UsageTurnRepository;
import fr.claudegateway.user.AuthProvider;
import fr.claudegateway.user.User;
import fr.claudegateway.user.UserRepository;
import fr.claudegateway.user.UserRole;

/** F-313 / SF-313-01 — la table, le coût dans {@code usage_turns}, l'isolation et la cascade, sur la vraie base de test. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class MessageReviewPersistenceIntegrationTest {

    @Autowired private AtelierMessageRepository messages;
    @Autowired private MessageReviewRepository reviews;
    @Autowired private WorkspaceRepository workspaces;
    @Autowired private UserRepository users;
    @Autowired private UsageTurnRepository usage;
    @Autowired private UsageLedgerService ledger;
    @Autowired private ProviderCostCalculator costs;
    @Autowired private ByokKeyService byok;
    @Autowired private AtelierProperties atelier;
    @Autowired private Clock clock;

    @Autowired private MockMvc mockMvc;
    @Autowired private JwtService jwtService;
    @Autowired private SubscriptionRepository subscriptions;
    @Autowired private WorkspaceService workspaceService;

    private final AIProvider provider = mock(AIProvider.class);
    private UUID alice;
    private UUID bob;
    private UUID workspaceId;

    @BeforeEach
    void setUp() {
        alice = user();
        bob = user();
        Workspace workspace = new Workspace();
        workspace.setUserId(alice);
        workspace.setName("Relecture");
        workspace.setSource(WorkspaceSource.ARCHIVE);
        workspaceId = workspaces.save(workspace).getId();
        when(provider.complete(any())).thenReturn(new ChatCompletionResult("===VERDICT===\n{\"constats\":["
                + "{\"nature\":\"CONTREDIT\",\"passage\":\"7 sites\",\"preuve\":\"9 sites\",\"source\":\"P1\","
                + "\"explication\":\"Neuf.\"}]}", "claude-opus-5-5", 10_000, 500));
    }

    private UUID user() {
        return users.save(User.builder().email("relecteur-" + UUID.randomUUID() + "@ex.com").emailVerified(true)
                .provider(AuthProvider.LOCAL).role(UserRole.USER).build()).getId();
    }

    private AtelierMessage message(UUID owner, String role, String content) {
        return messages.saveAndFlush(AtelierMessage.builder().workspaceId(workspaceId).userId(owner).role(role)
                .content(content).build());
    }

    @Test
    @DisplayName("verdict et coût persistés ; les paroles d'un autre compte n'entrent pas ; la cascade efface")
    void persistedIsolatedAndCascaded() {
        message(alice, "USER", "il y a 9 sites");
        message(bob, "USER", "sites SECRETDEBOB");
        AtelierMessage reply = message(alice, "ASSISTANT", "```message\nIl reste 7 sites.\n```");

        new MessageReviewService(messages, reviews, provider, byok, ledger, costs,
                new MessageReviewProperties(true, null, null, null, null, null), atelier, clock,
                new MessageReviewServiceTest.Direct()).reviewAfterTurn(alice, workspaceId, reply, List.of());

        MessageReview row = reviews.findByUserIdAndWorkspaceIdAndMessageIdOrderByBlockIndexAsc(alice, workspaceId,
                reply.getId()).get(0);
        assertThat(row.getStatus()).isEqualTo(MessageReview.Status.RELU);
        assertThat(row.getVerdict()).isEqualTo(ReviewVerdict.Nature.CONTREDIT);
        // 10 000 jetons à 4 $/M et 500 à 20 $/M.
        assertThat(row.getProviderCostUsd()).isEqualByComparingTo("0.05");
        assertThat(ReviewVerdict.findingsFrom(row.getFindings())).hasSize(1);
        assertThat(reviews.findByUserIdAndWorkspaceIdAndMessageIdOrderByBlockIndexAsc(bob, workspaceId,
                reply.getId())).isEmpty();

        assertThat(usage.findAll().stream().filter(turn -> alice.equals(turn.getUserId()))).singleElement()
                .satisfies(turn -> {
                    assertThat(turn.getKind()).isEqualTo(UsageTurn.Kind.ANNEXE);
                    assertThat(turn.getWorkspaceId()).isEqualTo(workspaceId);
                    assertThat(turn.getProviderCostUsd()).isEqualByComparingTo("0.05");
                });

        ArgumentCaptor<ChatCompletionRequest> sent = ArgumentCaptor.forClass(ChatCompletionRequest.class);
        verify(provider).complete(sent.capture());
        assertThat(sent.getValue().messages().get(0).content()).contains("il y a 9 sites")
                .doesNotContain("SECRETDEBOB");

        messages.deleteById(reply.getId());
        messages.flush();
        assertThat(reviews.findById(row.getId())).isEmpty();
        assertThat(OffsetDateTime.now(clock)).isAfterOrEqualTo(row.getCreatedAt());
    }

    // -------------------------------------------------------------- SF-313-02 : ce que l'écran voit

    private MessageReviewReader reader(String mode) {
        return new MessageReviewReader(workspaceService, reviews,
                new MessageReviewProperties(true, mode, null, null, null, null), clock);
    }

    private void row(UUID messageId, int index, MessageReviewProperties.Mode mode, MessageReview.Status status,
            boolean finding, long ageMinutes) {
        reviews.saveAndFlush(MessageReview.builder().userId(alice).workspaceId(workspaceId).messageId(messageId)
                .blockIndex(index).mode(mode).status(status).promptVersion("v1")
                .findings(finding ? "[{\"nature\":\"CONTREDIT\",\"passage\":\"7\",\"preuve\":\"9\",\"source\":\"P1\","
                        + "\"explication\":\"x\"}]" : "[]")
                .findingsCount(finding ? 1 : 0).createdAt(OffsetDateTime.now(clock).minusMinutes(ageMinutes)).build());
    }

    @Test
    @DisplayName("actif : signalés et en cours seulement ; un verdict né en observation reste invisible")
    void onlyActiveFindingsAreShown() {
        UUID messageId = message(alice, "ASSISTANT", "x").getId();
        MessageReviewProperties.Mode actif = MessageReviewProperties.Mode.ACTIF;
        row(messageId, 0, actif, MessageReview.Status.RELU, true, 1);
        row(messageId, 1, actif, MessageReview.Status.RELU, false, 1);
        row(messageId, 2, actif, MessageReview.Status.EN_COURS, false, 1);
        row(messageId, 3, actif, MessageReview.Status.EN_COURS, false, 30);
        row(messageId, 4, MessageReviewProperties.Mode.OBSERVATION, MessageReview.Status.RELU, true, 1);

        MessageReviewReader.Reviews shown = reader("ACTIF").list(alice, workspaceId);

        assertThat(shown.active()).isTrue();
        assertThat(shown.reviews()).extracting(MessageReviewReader.Item::blockIndex).containsExactly(0, 2);
        assertThat(shown.reviews().get(0).findings()).hasSize(1);
        assertThat(shown.reviews().get(1).pending()).isTrue();
        assertThat(reader("OBSERVATION").list(alice, workspaceId))
                .isEqualTo(new MessageReviewReader.Reviews(false, List.of()));
    }

    @Test
    @DisplayName("la route : 401 sans jeton, muette en observation, 404 pour Bob sur le terminal d'Alice")
    void theRoute() throws Exception {
        String url = "/api/workspaces/" + workspaceId + "/messages/reviews";
        row(message(alice, "ASSISTANT", "x").getId(), 0, MessageReviewProperties.Mode.OBSERVATION,
                MessageReview.Status.RELU, true, 1);

        mockMvc.perform(get(url).contextPath("/api")).andExpect(status().isUnauthorized());
        mockMvc.perform(get(url).contextPath("/api").header("Authorization", "Bearer " + token(alice)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.active").value(false))
                .andExpect(jsonPath("$.reviews.length()").value(0));
        mockMvc.perform(get(url).contextPath("/api").header("Authorization", "Bearer " + token(bob)))
                .andExpect(status().isNotFound());
    }

    private String token(UUID userId) {
        subscriptions.save(Subscription.builder().userId(userId).planCode(PlanCode.GOLD)
                .status(SubscriptionStatus.ACTIVE).build());
        return jwtService.generateToken(users.findById(userId).orElseThrow());
    }
}
