package fr.claudegateway.runner.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.push.PushEvent;
import fr.claudegateway.push.PushNotificationService;
import fr.claudegateway.runner.RunnerIdentity;
import fr.claudegateway.runner.audit.RunnerAuditRepository;
import fr.claudegateway.runner.host.RunnerHostRepository;

/** La règle d'ingestion des process de fond (F-293 / SF-293-01), sans base. */
class BackgroundProcessServiceTest {

    private static final OffsetDateTime NOW = OffsetDateTime.of(2026, 12, 9, 10, 0, 0, 0, ZoneOffset.UTC);

    private final UUID userId = UUID.randomUUID();
    private final UUID hostId = UUID.randomUUID();
    private final RunnerIdentity identity = new RunnerIdentity(UUID.randomUUID(), userId, hostId);

    private BackgroundProcessRepository repository;
    private RunnerAuditRepository audit;
    private PushNotificationService push;
    private BackgroundProcessService service;
    private final Map<String, BackgroundProcess> table = new HashMap<>();

    @BeforeEach
    void setUp() {
        repository = mock(BackgroundProcessRepository.class);
        audit = mock(RunnerAuditRepository.class);
        push = mock(PushNotificationService.class);
        when(repository.findByUserIdAndHostId(userId, hostId)).thenAnswer(i -> new ArrayList<>(table.values()));
        when(repository.save(any())).thenAnswer(i -> {
            BackgroundProcess p = i.getArgument(0);
            table.put(p.getProcessKey(), p);
            return p;
        });
        when(audit.findWorkspaceOfCall(any(), any(), anyString(), any(), any())).thenReturn(List.of());
        service = new BackgroundProcessService(repository, audit, mock(RunnerHostRepository.class),
                mock(WorkspaceRepository.class), push, Clock.fixed(Instant.from(NOW), ZoneOffset.UTC));
    }

    private static ProcessSnapshot.Entry entry(String key, String state, OffsetDateTime startedAt) {
        return new ProcessSnapshot.Entry(key, "FILE", null, null, state, null, null, null, null, null, null,
                startedAt, null, null, null);
    }

    private int ingest(ProcessSnapshot.Entry... entries) {
        return service.ingest(identity, new ProcessSnapshot(List.of(entries)));
    }

    @Test
    @DisplayName("crée puis met à jour la même clé, pour le compte et le poste du jeton")
    void createsThenUpdates() {
        ingest(new ProcessSnapshot.Entry("file:c1/audit", "FILE", "Audit", "c1", null, "IAM", 1.0, 43.0,
                "comptes", null, null, NOW.minusMinutes(5), NOW, null, List.of("a")));
        ingest(new ProcessSnapshot.Entry("file:c1/audit", "FILE", "Audit", "c1", null, "S3", 12.0, 43.0,
                "comptes", null, null, NOW.minusMinutes(5), NOW, null, null));
        assertThat(table).hasSize(1);
        BackgroundProcess p = table.get("file:c1/audit");
        assertThat(p.getUserId()).isEqualTo(userId);
        assertThat(p.getHostId()).isEqualTo(hostId);
        assertThat(p.getStep()).isEqualTo("S3");
        assertThat(p.getDone()).isEqualTo(12.0);
        assertThat(p.getStartedAt()).isEqualTo(NOW.minusMinutes(5));
    }

    @Test
    @DisplayName("ignore les entrées sans clé ou hors forme, borne à 30 entrées")
    void ignoresInvalidEntriesAndBounds() {
        List<ProcessSnapshot.Entry> many = new ArrayList<>();
        many.add(entry(null, null, null));
        many.add(entry("a b", null, null));
        for (int i = 0; i < 40; i++) {
            many.add(entry("bg:bash_" + i + "@1", null, null));
        }
        int stored = service.ingest(identity, new ProcessSnapshot(many));
        assertThat(stored).isEqualTo(BackgroundProcessService.MAX_ENTRIES);
        assertThat(table).hasSize(BackgroundProcessService.MAX_ENTRIES);
    }

    @Test
    @DisplayName("le sujet vient de runner_audit, filtré par compte ET poste")
    void attributesWorkspaceFromAudit() {
        UUID workspace = UUID.randomUUID();
        when(audit.findWorkspaceOfCall(eq(userId), eq(hostId), eq("toolu_9"), any(), any()))
                .thenReturn(List.of(workspace));
        ingest(new ProcessSnapshot.Entry("file:toolu_9/x", "FILE", null, "toolu_9", null, null, null, null, null,
                null, null, null, null, null, null));
        assertThat(table.get("file:toolu_9/x").getWorkspaceId()).isEqualTo(workspace);
    }

    @Test
    @DisplayName("un identifiant d'appel hors forme n'est jamais cherché")
    void ignoresMalformedCallId() {
        ingest(new ProcessSnapshot.Entry("file:x/y", "FILE", null, "'; drop", null, null, null, null, null,
                null, null, null, null, null, null));
        verify(audit, never()).findWorkspaceOfCall(any(), any(), anyString(), any(), any());
        assertThat(table.get("file:x/y").getCallId()).isNull();
    }

    @Test
    @DisplayName("fin d'un process de plus de 2 min : PROCESS_DONE, une seule fois")
    void notifiesLongProcessOnce() {
        ingest(entry("file:c/a", "RUNNING", NOW.minusMinutes(30)));
        ingest(entry("file:c/a", "DONE", NOW.minusMinutes(30)));
        ingest(entry("file:c/a", "DONE", NOW.minusMinutes(30)));
        verify(push, times(1)).notify(eq(userId), any(), eq(PushEvent.PROCESS_DONE), eq("/forge/voir"));
    }

    @Test
    @DisplayName("échec : PROCESS_FAILED ; process court : rien ; arrêté par un geste : rien")
    void failureShortAndKilled() {
        ingest(entry("file:c/f", "RUNNING", NOW.minusMinutes(10)), entry("file:c/s", "RUNNING", NOW.minusSeconds(30)),
                entry("bg:k@1", "RUNNING", NOW.minusMinutes(10)));
        ingest(entry("file:c/f", "FAILED", NOW.minusMinutes(10)), entry("file:c/s", "DONE", NOW.minusSeconds(30)),
                entry("bg:k@1", "KILLED", NOW.minusMinutes(10)));
        verify(push, times(1)).notify(eq(userId), any(), eq(PushEvent.PROCESS_FAILED), anyString());
        verify(push, never()).notify(any(), any(), eq(PushEvent.PROCESS_DONE), anyString());
    }

    @Test
    @DisplayName("absent de l'instantané : perdu de vue, et notifié comme un échec")
    void absentBecomesLost() {
        ingest(entry("bg:bash_1@1", "RUNNING", NOW.minusMinutes(10)));
        service.ingest(identity, new ProcessSnapshot(Collections.emptyList()));
        BackgroundProcess p = table.get("bg:bash_1@1");
        assertThat(p.getState()).isEqualTo(BackgroundProcessState.LOST);
        assertThat(p.getMessage()).isEqualTo(BackgroundProcessService.LOST_MESSAGE);
        verify(push).notify(eq(userId), any(), eq(PushEvent.PROCESS_FAILED), anyString());
    }

    @Test
    @DisplayName("un instantané en retard ne ressuscite pas un process fini")
    void endedProcessDoesNotResurrect() {
        ingest(entry("file:c/a", "DONE", NOW.minusMinutes(1)));
        ingest(entry("file:c/a", "RUNNING", NOW.minusMinutes(1)));
        assertThat(table.get("file:c/a").getState()).isEqualTo(BackgroundProcessState.DONE);
    }

    @Test
    @DisplayName("normalisation : textes bornés, caractères de contrôle retirés, nombres invalides écartés, 8 lignes")
    void normalises() {
        assertThat(BackgroundProcessService.clean("  a\u0007b  ", 80)).isEqualTo("a b");
        assertThat(BackgroundProcessService.clean("x".repeat(100), 80)).hasSize(80);
        assertThat(BackgroundProcessService.clean("   ", 80)).isNull();
        assertThat(BackgroundProcessService.count(-1.0)).isNull();
        assertThat(BackgroundProcessService.count(Double.NaN)).isNull();
        assertThat(BackgroundProcessService.count(3.0)).isEqualTo(3.0);
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            lines.add("ligne " + i);
        }
        String tail = BackgroundProcessService.tail(lines);
        assertThat(tail.split("\n")).hasSize(8).startsWith("ligne 12").endsWith("ligne 19");
    }

    @Test
    @DisplayName("ménage : les process finis depuis plus de 7 jours de ce poste sont purgés")
    void purgesOldEnded() {
        ingest();
        verify(repository).purgeEnded(userId, hostId, NOW.minusDays(7));
    }
}
