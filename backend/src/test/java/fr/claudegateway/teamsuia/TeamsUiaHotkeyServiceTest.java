package fr.claudegateway.teamsuia;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

import fr.claudegateway.atelier.AtelierMcpTurnLauncher;
import fr.claudegateway.atelier.TeamsCardRef;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.deposit.DepositResponse;
import fr.claudegateway.push.PushEvent;
import fr.claudegateway.push.PushNotificationService;
import fr.claudegateway.runner.RunnerStatusService;
import fr.claudegateway.runner.host.RunnerHostService;
import fr.claudegateway.runner.relay.RunnerCallRouter;

/**
 * F-283 / SF-283-04 — un appui sur le raccourci ; F-285 / SF-285-03 — par défaut il dépose une carte à valider, le
 * réglage « Envoyer sans confirmation » garde l'envoi direct.
 */
class TeamsUiaHotkeyServiceTest {

    private final UUID userId = UUID.randomUUID();
    private final UUID hostId = UUID.randomUUID();
    private final UUID workspaceId = UUID.randomUUID();
    private TeamsUiaHotkeyRepository repository;
    private TeamsUiaCollectService collect;
    private AtelierMcpTurnLauncher launcher;
    private WorkspaceRepository workspaces;
    private PushNotificationService push;
    private TeamsUiaHotkeyService service;

    @BeforeEach
    void setUp() {
        repository = mock(TeamsUiaHotkeyRepository.class);
        collect = mock(TeamsUiaCollectService.class);
        launcher = mock(AtelierMcpTurnLauncher.class);
        workspaces = mock(WorkspaceRepository.class);
        push = mock(PushNotificationService.class);
        service = new TeamsUiaHotkeyService(repository, mock(RunnerHostService.class), mock(RunnerStatusService.class),
                workspaces, collect, launcher, mock(RunnerCallRouter.class), new ObjectMapper());
        service.setPush(push);
        Workspace workspace = new Workspace();
        workspace.setId(workspaceId);
        workspace.setUserId(userId);
        workspace.setName("Lot 4");
        workspace.setHostId(hostId);
        when(workspaces.findByIdAndUserId(workspaceId, userId)).thenReturn(Optional.of(workspace));
    }

    private void enabled(boolean on) {
        enabled(on, true);
    }

    private void enabled(boolean on, boolean direct) {
        when(repository.findByHostIdAndUserId(hostId, userId)).thenReturn(Optional.of(TeamsUiaHotkey.builder()
                .hostId(hostId).userId(userId).enabled(on).combo("Ctrl+Alt+T").workspaceId(workspaceId)
                .sendWithoutConfirm(direct).updatedAt(OffsetDateTime.now()).build()));
    }

    private void collects(TeamsUiaCollectService.CollectResult result) {
        when(collect.collect(userId, workspaceId, false, "raccourci", TeamsUiaCollection.STATUS_PENDING))
                .thenReturn(result);
    }

    @Test
    void parDefautUnAppuiDeposeUneCarteAValiderSansJamaisLancerDeTour() {
        enabled(true, false);
        UUID collectionId = UUID.randomUUID();
        collects(new TeamsUiaCollectService.CollectResult(collectionId, "Projet Alpha", 3, 5, "bloc", List.of(),
                null, List.of(message("Naïma Kherbouche", false), message(null, true), message("Paul Martin", false)),
                null, false, TeamsUiaCollection.STATUS_PENDING, TeamsUiaCollection.ORIGIN_HOTKEY, null));

        TeamsUiaHotkeyService.PressResult result = service.press(userId, hostId);

        assertThat(result.sent()).isFalse();
        assertThat(result.pending()).isTrue();
        assertThat(result.collectionId()).isEqualTo(collectionId);
        assertThat(result.summary())
                .isEqualTo("Teams → Lot 4 · 3 messages de Naïma Kherbouche, Paul Martin, à valider");
        // D5 : jamais de tour ni de consommation avant la validation.
        verify(launcher, never()).launch(any(), any(), anyString(), anyString());
        verify(collect, never()).commit(any(), any(), any());
        verify(push).notify(userId, workspaceId, PushEvent.TEAMS_AWAITING_VALIDATION, "/atelier/" + workspaceId);
    }

    @Test
    void validerFaitCeQueFaisaitLAppui() {
        UUID collectionId = UUID.randomUUID();
        when(collect.requirePending(userId, workspaceId, collectionId)).thenReturn(result(collectionId, 2, "bloc",
                List.of()));
        when(launcher.launch(eq(userId), eq(workspaceId), anyString(), eq("Raccourci Teams")))
                .thenReturn(new AtelierMcpTurnLauncher.LaunchResult(UUID.randomUUID(), false, null, false));

        TeamsUiaHotkeyService.PressResult result = service.validate(userId, workspaceId, collectionId);

        assertThat(result.sent()).isTrue();
        verify(launcher).launch(userId, workspaceId, TeamsCardRef.attach("bloc", collectionId), "Raccourci Teams");
        verify(collect).commit(userId, workspaceId, collectionId);
    }

    @Test
    void uneFilePleineLaisseLaCarteEnAttente() {
        UUID collectionId = UUID.randomUUID();
        when(collect.requirePending(userId, workspaceId, collectionId)).thenReturn(result(collectionId, 2, "bloc",
                List.of()));
        when(launcher.launch(eq(userId), eq(workspaceId), anyString(), eq("Raccourci Teams")))
                .thenReturn(new AtelierMcpTurnLauncher.LaunchResult(null, true, null, true));

        assertThat(service.validate(userId, workspaceId, collectionId).sent()).isFalse();
        verify(collect, never()).commit(any(), any(), any());
    }

    @Test
    void unPosteNeValideQueLesCartesDeSesSujets() {
        UUID collectionId = UUID.randomUUID();
        when(collect.workspaceOf(userId, collectionId)).thenReturn(workspaceId);
        UUID otherHost = UUID.randomUUID();
        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> service.validateFromHost(userId, otherHost, collectionId))
                .isInstanceOf(TeamsUiaCollectionNotFoundException.class);
        verify(launcher, never()).launch(any(), any(), anyString(), anyString());
    }

    private static TeamsUiaCollectService.PreviewMessage message(String author, boolean mine) {
        return new TeamsUiaCollectService.PreviewMessage(UUID.randomUUID().toString(), author, mine, null, null, null,
                "texte", List.of(), false, true, null);
    }

    @Test
    void sansConfirmationUnAppuiEnvoieLeBlocEtLesCapturesAuSujet() {
        enabled(true);
        DepositResponse.DepositedFile capture = new DepositResponse.DepositedFile(UUID.randomUUID(),
                ".atelier/entrees/teams-capture.jpg", 10, "RUNNER");
        UUID collectionId = UUID.randomUUID();
        collects(result(collectionId, 2, "Conversation Teams « David Martin » — 2 nouveaux messages",
                List.of(capture)));
        when(collect.commit(userId, workspaceId, collectionId)).thenReturn(true);
        when(launcher.launch(eq(userId), eq(workspaceId), anyString(), eq("Raccourci Teams")))
                .thenReturn(new AtelierMcpTurnLauncher.LaunchResult(UUID.randomUUID(), true, "s1", false));

        TeamsUiaHotkeyService.PressResult result = service.press(userId, hostId);

        assertThat(result.sent()).isTrue();
        assertThat(result.message()).contains("2 message(s)").contains("précision");
        // F-285 / SF-285-01 : l'envoi consomme, et la marque de la carte Teams voyage avec le texte.
        verify(collect).commit(userId, workspaceId, collectionId);
        verify(launcher).launch(userId, workspaceId, TeamsCardRef.attach(
                "Conversation Teams « David Martin » — 2 nouveaux messages\n[Image #1 = .atelier/entrees/teams-capture.jpg]",
                collectionId), "Raccourci Teams");
    }

    private static TeamsUiaCollectService.CollectResult result(UUID id, int count, String block,
            List<DepositResponse.DepositedFile> deposits) {
        return new TeamsUiaCollectService.CollectResult(id, "David Martin", count, 5, block, deposits, null, List.of(),
                null, false, TeamsUiaCollection.STATUS_PREVIEW, TeamsUiaCollection.ORIGIN_HOTKEY, null);
    }

    @Test
    void rienDeNouveauOuDesactiveNEnvoieRien() {
        enabled(true);
        UUID empty = UUID.randomUUID();
        collects(result(empty, 0, null, List.of()));
        assertThat(service.press(userId, hostId).sent()).isFalse();
        // Rien de nouveau : pas de carte vide en attente.
        verify(collect).cancel(userId, workspaceId, empty);

        enabled(false);
        assertThat(service.press(userId, hostId).message()).contains("désactivé");
        verify(launcher, never()).launch(any(), any(), anyString(), anyString());
    }

    @Test
    void teamsFermeEstDit() {
        enabled(true);
        when(collect.collect(userId, workspaceId, false, "raccourci", TeamsUiaCollection.STATUS_PENDING))
                .thenThrow(new TeamsUiaException("teams_closed", "Teams n'est pas ouvert sur ce poste."));
        assertThat(service.press(userId, hostId).message()).isEqualTo("Teams n'est pas ouvert sur ce poste.");
    }

    @Test
    void combinaisons() {
        assertThat(TeamsUiaHotkeyService.normalizeCombo(null)).isEqualTo("Ctrl+Alt+T");
        assertThat(TeamsUiaHotkeyService.normalizeCombo("ctrl + shift + f9")).isEqualTo("Ctrl+Shift+F9");
        assertThat(TeamsUiaHotkeyService.normalizeCombo("Win+1")).isEqualTo("Win+1");
        assertThat(TeamsUiaHotkeyService.normalizeCombo("Shift+T")).isNull();
        assertThat(TeamsUiaHotkeyService.normalizeCombo("T")).isNull();
        assertThat(TeamsUiaHotkeyService.normalizeCombo("Ctrl+Alt+Entrée")).isNull();
    }
}
