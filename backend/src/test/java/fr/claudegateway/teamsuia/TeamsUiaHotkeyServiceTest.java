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
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.deposit.DepositResponse;
import fr.claudegateway.runner.RunnerStatusService;
import fr.claudegateway.runner.host.RunnerHostService;
import fr.claudegateway.runner.relay.RunnerCallRouter;

/** F-283 / SF-283-04 — un appui sur le raccourci envoie les messages nouveaux au sujet choisi. */
class TeamsUiaHotkeyServiceTest {

    private final UUID userId = UUID.randomUUID();
    private final UUID hostId = UUID.randomUUID();
    private final UUID workspaceId = UUID.randomUUID();
    private TeamsUiaHotkeyRepository repository;
    private TeamsUiaCollectService collect;
    private AtelierMcpTurnLauncher launcher;
    private TeamsUiaHotkeyService service;

    @BeforeEach
    void setUp() {
        repository = mock(TeamsUiaHotkeyRepository.class);
        collect = mock(TeamsUiaCollectService.class);
        launcher = mock(AtelierMcpTurnLauncher.class);
        service = new TeamsUiaHotkeyService(repository, mock(RunnerHostService.class), mock(RunnerStatusService.class),
                mock(WorkspaceRepository.class), collect, launcher, mock(RunnerCallRouter.class), new ObjectMapper());
    }

    private void enabled(boolean on) {
        when(repository.findByHostIdAndUserId(hostId, userId)).thenReturn(Optional.of(TeamsUiaHotkey.builder()
                .hostId(hostId).userId(userId).enabled(on).combo("Ctrl+Alt+T").workspaceId(workspaceId)
                .updatedAt(OffsetDateTime.now()).build()));
    }

    @Test
    void unAppuiEnvoieLeBlocEtLesCapturesAuSujet() {
        enabled(true);
        DepositResponse.DepositedFile capture = new DepositResponse.DepositedFile(UUID.randomUUID(),
                ".atelier/entrees/teams-capture.jpg", 10, "RUNNER");
        UUID collectionId = UUID.randomUUID();
        when(collect.collect(userId, workspaceId, false, "raccourci")).thenReturn(result(collectionId, 2,
                "Conversation Teams « David Martin » — 2 nouveaux messages", List.of(capture)));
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
        when(collect.collect(userId, workspaceId, false, "raccourci")).thenReturn(
                result(UUID.randomUUID(), 0, null, List.of()));
        assertThat(service.press(userId, hostId).sent()).isFalse();

        enabled(false);
        assertThat(service.press(userId, hostId).message()).contains("désactivé");
        verify(launcher, never()).launch(any(), any(), anyString(), anyString());
    }

    @Test
    void teamsFermeEstDit() {
        enabled(true);
        when(collect.collect(userId, workspaceId, false, "raccourci"))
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
