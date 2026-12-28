package fr.claudegateway.atelier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import fr.claudegateway.agent.AgentTool;
import fr.claudegateway.agent.AiAgentProvider;
import fr.claudegateway.agent.StubAiAgentProvider;
import fr.claudegateway.atelier.skills.SkillCatalogService;
import fr.claudegateway.atelier.skills.SkillEntry;
import fr.claudegateway.byok.ByokKeyService;
import fr.claudegateway.quota.QuotaService;

/**
 * F-304 / SF-304-01 — la porte des faits d'un message prêt à partir, dans la boucle : relance unique sur un fait non
 * relu, bandeau « Non vérifié » et verdict dans le relevé si l'écart persiste, rien sans bloc.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AtelierChatServiceFactCheckTest {

    @Mock private WorkspaceService workspaceService;
    @Mock private AtelierMessageRepository messageRepository;
    @Mock private ByokKeyService byokKeyService;
    @Mock private QuotaService quotaService;
    @Mock private fr.claudegateway.git.GitTokenService gitTokenService;
    @Mock private fr.claudegateway.git.GitHubClient gitHubClient;
    @Mock private fr.claudegateway.runner.exec.RunnerToolGateway runnerToolGateway;
    @Mock private fr.claudegateway.runner.channel.RunnerCallDispatcher runnerCallDispatcher;
    @Mock private fr.claudegateway.runner.exec.RunnerConfirmationGate confirmationGate;
    @Mock private fr.claudegateway.runner.audit.RunnerAuditService runnerAuditService;
    @Mock private fr.claudegateway.runner.host.RunnerHostService runnerHostService;
    @Mock private SkillCatalogService skills;

    private StubAiAgentProvider agentProvider;
    private AtelierChatService service;
    private final UUID userId = UUID.randomUUID();
    private final UUID workspaceId = UUID.randomUUID();
    private Workspace workspace;

    @BeforeEach
    void setUp() {
        agentProvider = new StubAiAgentProvider();
        service = new AtelierChatService(workspaceService, messageRepository, (AiAgentProvider) agentProvider,
                byokKeyService, quotaService,
                new fr.claudegateway.atelier.git.GitWorkspaceService(workspaceService, gitTokenService,
                        gitHubClient, new fr.claudegateway.git.GitProperties(null, null, null, null, null, null)),
                runnerToolGateway, runnerCallDispatcher, confirmationGate, runnerAuditService,
                fr.claudegateway.runner.relay.RunnerRelayBroadcaster.disabled(),
                runnerHostService,
                new AtelierProperties(null, null, null, null, null, null, null, null, null, null, null, null, true));
        service.setSkillCatalog(skills);
        service.setMessageFactGate(new fr.claudegateway.atelier.factcheck.MessageFactGate(messageRepository, null,
                java.time.Clock.systemUTC(), true, 60, true, true));
        when(byokKeyService.resolveActiveApiKey(userId)).thenReturn(Optional.empty());
        when(quotaService.currentUsage(userId)).thenReturn(
                new fr.claudegateway.quota.UsageSnapshot(0L, 12_000_000L, 12_000_000L, null, null));
        when(messageRepository.findByWorkspaceIdAndUserIdOrderByCreatedAtAsc(workspaceId, userId))
                .thenReturn(List.of());
        when(messageRepository.save(any(AtelierMessage.class))).thenAnswer(invocation -> {
            AtelierMessage saved = invocation.getArgument(0);
            if (saved.getId() == null) {
                saved.setId(UUID.randomUUID());
            }
            return saved;
        });
        workspace = new Workspace();
        workspace.setId(workspaceId);
        workspace.setUserId(userId);
        workspace.setSource(WorkspaceSource.ARCHIVE);
        when(workspaceService.requireOwned(userId, workspaceId)).thenReturn(workspace);
        when(workspaceService.tree(userId, workspaceId)).thenReturn(List.of());
    }

    private static final String UNREAD = "Je préviens l'équipe :\n\n```message\nÀ : Paul\nLa bascule est à 14:00.\n```";
    private static final String FIXED = "Je préviens l'équipe :\n\n```message\nÀ : Paul\nLa bascule est cet après-midi.\n```";

    private AtelierMessage persistedAssistant() {
        org.mockito.ArgumentCaptor<AtelierMessage> saved = org.mockito.ArgumentCaptor.forClass(AtelierMessage.class);
        org.mockito.Mockito.verify(messageRepository, org.mockito.Mockito.atLeastOnce()).save(saved.capture());
        return saved.getAllValues().stream().filter(m -> "ASSISTANT".equals(m.getRole())).reduce((a, b) -> b)
                .orElseThrow();
    }

    @Test
    void anUnreadFactRelaunchesOnceAndACorrectedMessageHasNoBanner() {
        agentProvider.enqueueFinal(UNREAD);
        agentProvider.enqueueFinal(FIXED);

        AtelierChatService.AtelierChatResult result = service.chat(userId, workspaceId, "préviens Paul");

        assertThat(result.reply()).isEqualTo(FIXED);
        assertThat(String.valueOf(agentProvider.lastRequest.messages()))
                .contains("[Contrôle des faits de la gateway]").contains("heure « 14:00 »");
        assertThat(persistedAssistant().getTerminalJson()).contains("\"factCheck\"").contains("\"unverified\":[]");
    }

    @Test
    void aFactStillUnreadAfterTheRelaunchIsBannedAndRecorded() {
        agentProvider.enqueueFinal(UNREAD);
        agentProvider.enqueueFinal(UNREAD);

        AtelierChatService.AtelierChatResult result = service.chat(userId, workspaceId, "préviens Paul");

        assertThat(result.reply()).startsWith(UNREAD).contains("**Non vérifié — contrôle des faits**")
                .contains("heure « 14:00 »");
        assertThat(persistedAssistant().getTerminalJson()).contains("\"factCheck\"")
                .contains("\"unverified\":[{\"kind\":\"HEURE\"");
        // SF-304-03 : le même verdict part avec la fin du flux.
        assertThat(result.factCheck().at("/blocks/0/unverified/0/text").asText()).isEqualTo("14:00");
        assertThat(AtelierChatController.StreamDone.of(result, false, null).factCheck()).isEqualTo(result.factCheck());
    }

    /** SF-312-02 : Teams illisible ici (pas de poste) ⇒ la mention part à l'écran, sans un passage de plus. */
    @Test
    void anUnverifiableFollowUpIsToldWithoutAnyExtraPass() {
        String followUp = "```message\nÀ : Paul Durand\nBonjour Paul, je te relance sur les accès.\n```";
        agentProvider.enqueueFinal(followUp);
        agentProvider.enqueueFinal("ne doit pas être demandé");

        AtelierChatService.AtelierChatResult result = service.chat(userId, workspaceId, "prépare la relance");

        assertThat(result.reply()).isEqualTo(followUp);
        assertThat(result.factCheck().at("/blocks/0/followUp/state").asText()).isEqualTo("NON_LU");
    }

    /** SF-312-03 : un constat seul porte sa réserve à l'écran, sans un passage de plus. */
    @Test
    void aSingleFindingIsToldWithoutAnyExtraPass() {
        String finding = "```message\nÀ : Paul Durand\nBonjour Paul, le site est bien fermé.\n```";
        agentProvider.enqueueFinal(finding);
        agentProvider.enqueueFinal("ne doit pas être demandé");

        AtelierChatService.AtelierChatResult result = service.chat(userId, workspaceId, "écris à Paul que c'est fermé");

        assertThat(result.reply()).isEqualTo(finding);
        assertThat(result.factCheck().at("/blocks/0/singleFinding").asText())
                .isEqualTo("Bonjour Paul, le site est bien fermé.");
    }

    @Test
    void aSingleDigitCountKnownOnlyFromTheThreadSummaryRelaunches() {
        workspace.setChatThreadSummary("Résumé du fil : il reste 7 sites à migrer.");
        agentProvider.enqueueFinal("```message\nÀ : Paul\nIl reste 7 sites à migrer.\n```");
        agentProvider.enqueueFinal(FIXED);

        AtelierChatService.AtelierChatResult result = service.chat(userId, workspaceId, "préviens Paul");

        assertThat(result.reply()).isEqualTo(FIXED);
        assertThat(String.valueOf(agentProvider.lastRequest.messages()))
                .contains("[Contrôle des faits de la gateway]").contains("nombre « 7 sites »");
    }

    @Test
    void aFactSaidByTheUserIsRead() {
        agentProvider.enqueueFinal(UNREAD);

        AtelierChatService.AtelierChatResult result = service.chat(userId, workspaceId,
                "préviens Paul que la bascule est à 14h");

        assertThat(result.reply()).isEqualTo(UNREAD);
        assertThat(String.valueOf(agentProvider.lastRequest.messages())).doesNotContain("[Contrôle des faits");
    }

    @Test
    void aReplyWithoutMessageBlockIsNeverChecked() {
        agentProvider.enqueueFinal("La bascule est à 14:00.");

        AtelierChatService.AtelierChatResult result = service.chat(userId, workspaceId, "où en est-on ?");

        assertThat(result.reply()).isEqualTo("La bascule est à 14:00.");
        assertThat(result.factCheck()).isNull();
        assertThat(persistedAssistant().getTerminalJson() == null
                || !persistedAssistant().getTerminalJson().contains("factCheck")).isTrue();
    }

    /** F-313 / SF-313-01 — le relecteur reçoit la réponse enregistrée et les appels du tour ; la réponse ne change pas. */
    @Test
    void theReviewerGetsTheSavedReplyAndNeverChangesIt() {
        fr.claudegateway.atelier.review.MessageReviewService reviewer =
                org.mockito.Mockito.mock(fr.claudegateway.atelier.review.MessageReviewService.class);
        service.setMessageReviewService(reviewer);
        agentProvider.enqueueFinal(FIXED);

        AtelierChatService.AtelierChatResult result = service.chat(userId, workspaceId, "préviens Paul");

        assertThat(result.reply()).isEqualTo(FIXED);
        org.mockito.Mockito.verify(reviewer).reviewAfterTurn(org.mockito.ArgumentMatchers.eq(userId),
                org.mockito.ArgumentMatchers.eq(workspaceId),
                org.mockito.ArgumentMatchers.argThat(m -> m.getId() != null && FIXED.equals(m.getContent())),
                org.mockito.ArgumentMatchers.anyList());
    }

    /** F-306 / SF-306-01 — une fiche réunion n'est pas un message sortant : aucun contrôle, aucune relance, captée. */
    @Test
    void aMeetingBriefIsCapturedAndNeverCheckedAsAnOutgoingMessage() {
        fr.claudegateway.reunion.MeetingBriefCapture capture =
                org.mockito.Mockito.mock(fr.claudegateway.reunion.MeetingBriefCapture.class);
        service.setMeetingBriefCapture(capture);
        String brief = "Voici.\n\n```fiche-reunion\n# paiement\n## État\n- La bascule est à 14:00 (18/12, ticket)\n```";
        agentProvider.enqueueFinal(brief);
        agentProvider.enqueueFinal("ne doit pas être demandé");

        AtelierChatService.AtelierChatResult result = service.chat(userId, workspaceId, "prépare la fiche");

        assertThat(result.reply()).isEqualTo(brief);
        assertThat(result.factCheck()).isNull();
        UUID messageId = persistedAssistant().getId();
        org.mockito.Mockito.verify(capture).capture(userId, workspace, messageId, brief);
    }
}
