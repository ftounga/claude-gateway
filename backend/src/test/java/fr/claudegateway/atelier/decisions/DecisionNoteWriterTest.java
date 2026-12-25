package fr.claudegateway.atelier.decisions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import fr.claudegateway.ai.AIProvider;
import fr.claudegateway.ai.AIProviderException;
import fr.claudegateway.ai.ChatCompletionRequest;
import fr.claudegateway.ai.ChatCompletionResult;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceExecutionTarget;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.live.HostTurnActivity;
import fr.claudegateway.atelier.permission.AtelierPermissionService;
import fr.claudegateway.atelier.permission.PermissionEffect;
import fr.claudegateway.atelier.promptsource.PromptSourceStore;
import fr.claudegateway.pages.PageRepository;
import fr.claudegateway.pages.PageStore;
import fr.claudegateway.runner.RunnerStatusService;
import fr.claudegateway.runner.audit.RunnerAuditService;
import fr.claudegateway.runner.channel.RunnerCallResult;
import fr.claudegateway.runner.channel.RunnerTarget;
import fr.claudegateway.runner.exec.RunnerToolGateway;
import fr.claudegateway.runner.exec.RunnerToolGateway.Insertion;
import fr.claudegateway.runner.host.RunnerHostService;
import fr.claudegateway.user.AuthProvider;
import fr.claudegateway.user.User;
import fr.claudegateway.user.UserRepository;
import fr.claudegateway.user.UserRole;

/** F-311 / SF-311-03 — l'écriture dans la fiche, sur un poste simulé en mémoire et la base de test. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DecisionNoteWriterTest {

    private static final String FICHE = "# État\n\n## Statut\nen cours\n\n## Suivi\n- blocage : partiel\n";

    @Autowired private UserRepository users;
    @Autowired private WorkspaceRepository workspaces;
    @Autowired private DecisionNoteRepository notes;
    @Autowired private AtelierPermissionService permissions;
    @Autowired private PromptSourceStore promptSources;
    @Autowired private DecisionModelClient model;
    @Autowired private PageRepository pages;
    @Autowired private PageStore pageStore;
    @MockitoBean private AIProvider provider;

    /** Les fichiers du poste : « projet/chemin » → octets. */
    private final Map<String, byte[]> disk = new HashMap<>();
    private final RunnerStatusService status = mock(RunnerStatusService.class);
    private final RunnerHostService hosts = mock(RunnerHostService.class);
    private final HostTurnActivity activity = mock(HostTurnActivity.class);
    private final RunnerToolGateway gateway = mock(RunnerToolGateway.class);
    private final UUID host = UUID.randomUUID();
    private DecisionNoteWriter writer;
    private User ada;
    private Workspace pilotage;
    private Workspace facturation;

    @BeforeEach
    void setUp() {
        ada = user();
        pilotage = subject(ada, "pilotage");
        facturation = subject(ada, "facturation");
        disk.put("facturation/STATE.md", FICHE.getBytes(StandardCharsets.UTF_8));
        connected(true);
        when(hosts.declaredCapabilities(any())).thenReturn(Set.of("files", "insert_cas"));
        when(gateway.readFileBytes(any(), anyString(), anyString(), anyLong(), anyInt())).thenAnswer(i -> {
            byte[] all = disk.get(key(i.getArgument(0), i.getArgument(2)));
            if (all == null) {
                return RunnerCallResult.backendError("not_found", "absent");
            }
            return ok(Base64.getEncoder().encodeToString(all), all.length);
        });
        when(gateway.readFile(any(), anyString(), anyString())).thenAnswer(i -> ok(new String(
                disk.get(key(i.getArgument(0), i.getArgument(2))), StandardCharsets.UTF_8), 0));
        when(gateway.glob(any(), anyString(), any())).thenAnswer(i -> {
            String dir = ((RunnerTarget) i.getArgument(0)).projectPath() + "/";
            return ok(String.join("\n", disk.keySet().stream().filter(k -> k.startsWith(dir))
                    .map(k -> k.substring(dir.length())).filter(k -> !k.endsWith(".md")).toList()), 0);
        });
        when(gateway.insertIntoFile(any(), anyString(), anyString(), anyString(), any())).thenAnswer(i -> {
            String key = key(i.getArgument(0), i.getArgument(2));
            if (!FicheText.of(disk.get(key)).sha256().equals(i.getArgument(3))) {
                return RunnerCallResult.backendError("conflict", "changé");
            }
            disk.put(key, apply(disk.get(key), i.getArgument(4)));
            return ok("", disk.get(key).length);
        });
        writer = new DecisionNoteWriter(notes, workspaces, status, hosts, activity, permissions, gateway,
                mock(RunnerAuditService.class), promptSources, model, new StaleDeliverables(pages, pageStore, gateway),
                new DecisionNotesProperties(true, null, null), false, false);
        verdict("NOUVEAU", 0, "7");
    }

    @Test
    @DisplayName("la note s'écrit dans la fiche du sujet concerné, l'ancienne ligne est marquée, les livrables nommés")
    void writesIntoTheRightFiche() {
        disk.put("facturation/livrables/etat.html", "<td>Blocage facturation</td><td>Partiel</td>".getBytes());
        disk.put("facturation/livrables/etat.pdf", new byte[] {1});
        disk.put("facturation/livrables/autre.html", "<p>Rien à voir</p>".getBytes());
        UUID note = note(facturation).getId();

        writer.write(ada.getId(), facturation.getId());

        assertThat(fiche()).contains("## Statut\nen cours\n\n## Décisions notées automatiquement\n\n- ",
                " : Le blocage de la facturation est activé. — remplace : « partiel » (dit par l'utilisateur, "
                        + "terminal « pilotage »)\n",
                "- blocage : partiel (corrigé le ");
        DecisionNote written = notes.findById(note).orElseThrow();
        assertThat(written.getStatus()).isEqualTo(DecisionNote.Status.ECRITE);
        assertThat(written.getStaleDeliverables().lines())
                .containsExactly("livrables/etat.html", "livrables/etat.pdf");
        assertThat(new String(disk.get("facturation/livrables/etat.html"))).contains("Partiel");
    }

    @Test
    @DisplayName("déjà écrite par l'agent : fiche inchangée")
    void alreadyNoted() {
        verdict("DEJA", 7, "");
        UUID note = note(facturation).getId();

        writer.write(ada.getId(), facturation.getId());

        assertThat(fiche()).isEqualTo(FICHE);
        assertThat(notes.findById(note).orElseThrow().getStatus()).isEqualTo(DecisionNote.Status.DEJA_NOTEE);
    }

    @Test
    @DisplayName("poste éteint : attend sans appel au modèle ; reconnecté : écrite une seule fois")
    void waitsForTheHost() {
        connected(false);
        UUID note = note(facturation).getId();
        writer.write(ada.getId(), facturation.getId());
        assertWaiting(note, DecisionNoteWriter.OFFLINE);
        verify(provider, never()).complete(any(ChatCompletionRequest.class));

        connected(true);
        writer.write(ada.getId(), facturation.getId());
        writer.write(ada.getId(), facturation.getId());
        assertThat(fiche()).containsOnlyOnce("Le blocage de la facturation est activé.");
    }

    @Test
    @DisplayName("réponse du poste perdue après l'écriture : reconnue au passage suivant, sans doublon")
    void lostAnswerDoesNotDuplicate() {
        doAnswer(i -> {
            String key = key(i.getArgument(0), i.getArgument(2));
            disk.put(key, apply(disk.get(key), i.getArgument(4)));
            return RunnerCallResult.backendError("runner_timeout");
        }).when(gateway).insertIntoFile(any(), anyString(), anyString(), anyString(), any());
        UUID note = note(facturation).getId();
        writer.write(ada.getId(), facturation.getId());
        assertWaiting(note, DecisionNoteWriter.OFFLINE);

        release(note);
        writer.write(ada.getId(), facturation.getId());

        assertThat(notes.findById(note).orElseThrow().getStatus()).isEqualTo(DecisionNote.Status.ECRITE);
        assertThat(fiche()).containsOnlyOnce("Le blocage de la facturation est activé.");
    }

    @Test
    @DisplayName("fiche modifiée pendant la comparaison : rien d'écrasé, écrite au passage suivant")
    void concurrentChangeWins() {
        when(provider.complete(any(ChatCompletionRequest.class))).thenAnswer(i -> {
            disk.put("facturation/STATE.md", (fiche() + "- ligne de l'agent\n").getBytes(StandardCharsets.UTF_8));
            return answer("NOUVEAU", 0, "");
        });
        UUID note = note(facturation).getId();
        writer.write(ada.getId(), facturation.getId());
        assertThat(fiche()).isEqualTo(FICHE + "- ligne de l'agent\n");

        verdict("NOUVEAU", 0, "");
        release(note);
        writer.write(ada.getId(), facturation.getId());
        assertThat(fiche()).contains("- ligne de l'agent", "Le blocage de la facturation est activé.");
    }

    @Test
    @DisplayName("runner ancien, tour en cours, mode plan : la note attend avec sa raison")
    void waitsWithItsReason() {
        UUID note = note(facturation).getId();
        when(hosts.declaredCapabilities(any())).thenReturn(Set.of("files"));
        writer.write(ada.getId(), facturation.getId());
        assertWaiting(note, DecisionNoteWriter.UPDATE);

        when(hosts.declaredCapabilities(any())).thenReturn(Set.of("insert_cas"));
        when(activity.hostBusy(any(), any(), any(), anyBoolean())).thenReturn(true);
        writer.write(ada.getId(), facturation.getId());
        assertWaiting(note, DecisionNoteWriter.BUSY);

        when(activity.hostBusy(any(), any(), any(), anyBoolean())).thenReturn(false);
        pilotage.setChatThreadMode("ANSWER_PLAN");
        workspaces.save(pilotage);
        writer.write(ada.getId(), facturation.getId());
        assertWaiting(note, DecisionNoteWriter.READ_ONLY);
        assertThat(fiche()).isEqualTo(FICHE);
    }

    @Test
    @DisplayName("règle « demander », fiche absente, UTF-16 : rien n'est écrit et la raison est dite")
    void refusals() {
        permissions.setRule(ada.getId(), facturation.getId(), "edit_file", null, PermissionEffect.ASK);
        UUID denied = note(facturation).getId();
        writer.write(ada.getId(), facturation.getId());
        assertRefused(denied, "permissions");
        assertThat(fiche()).isEqualTo(FICHE);

        UUID absent = note(pilotage).getId();
        writer.write(ada.getId(), pilotage.getId());
        assertRefused(absent, "STATE.md");

        Workspace old = subject(ada, "ancien");
        disk.put("ancien/STATE.md", "## A".getBytes(StandardCharsets.UTF_16));
        UUID utf16 = note(old).getId();
        writer.write(ada.getId(), old.getId());
        assertRefused(utf16, "encodage");
    }

    @Test
    @DisplayName("modèle en panne : réessaie, puis écrit sans comparaison plutôt que de perdre la note")
    void modelDown() {
        when(provider.complete(any(ChatCompletionRequest.class))).thenThrow(new AIProviderException("panne", null));
        UUID note = note(facturation).getId();
        for (int i = 0; i < DecisionNoteWriter.COMPARE_ATTEMPTS; i++) {
            writer.write(ada.getId(), facturation.getId());
            assertThat(fiche()).isEqualTo(FICHE);
            release(note);
        }
        writer.write(ada.getId(), facturation.getId());
        assertThat(notes.findById(note).orElseThrow().getStatus()).isEqualTo(DecisionNote.Status.ECRITE);
    }

    @Test
    @DisplayName("isolation : un compte n'écrit jamais dans le sujet d'un autre")
    void isolation() {
        UUID note = note(facturation).getId();

        writer.write(user().getId(), facturation.getId());

        assertThat(fiche()).isEqualTo(FICHE);
        verify(gateway, never()).insertIntoFile(any(), anyString(), eq("STATE.md"), anyString(), any());
        assertThat(notes.findById(note).orElseThrow().getStatus()).isEqualTo(DecisionNote.Status.A_ECRIRE);
    }

    // ---- outillage ----

    private void assertWaiting(UUID id, String reason) {
        DecisionNote n = notes.findById(id).orElseThrow();
        assertThat(n.getStatus()).isEqualTo(DecisionNote.Status.A_ECRIRE);
        assertThat(n.getReason()).isEqualTo(reason);
    }

    private void assertRefused(UUID id, String reason) {
        DecisionNote n = notes.findById(id).orElseThrow();
        assertThat(n.getStatus()).isEqualTo(DecisionNote.Status.NON_ECRITE);
        assertThat(n.getReason()).contains(reason);
    }

    /** Le recul est écoulé. */
    private void release(UUID id) {
        DecisionNote n = notes.findById(id).orElseThrow();
        n.setLeaseUntil(null);
        notes.saveAndFlush(n);
    }

    private void connected(boolean yes) {
        when(status.hostStatus(any(), any())).thenReturn(new RunnerStatusService.RunnerStatus(yes, true,
                OffsetDateTime.now(), "bash", host, "poste", "dev", false));
    }

    private void verdict(String state, int line, String stale) {
        when(provider.complete(any(ChatCompletionRequest.class))).thenReturn(answer(state, line, stale));
    }

    private static ChatCompletionResult answer(String state, int line, String stale) {
        return new ChatCompletionResult("{\"notes\":[{\"n\":1,\"etat\":\"" + state + "\",\"ligne_deja\":" + line
                + ",\"lignes_perimees\":[" + stale + "]}]}", "claude-sonnet-5-5", 100, 10);
    }

    private String fiche() {
        return new String(disk.get("facturation/STATE.md"), StandardCharsets.UTF_8);
    }

    private static String key(RunnerTarget target, String path) {
        return target.projectPath() + "/" + path;
    }

    private static RunnerCallResult ok(String content, long bytes) {
        return new RunnerCallResult(true, content, false, null, 1L, bytes, null, null, "", false);
    }

    private static byte[] apply(byte[] before, List<Insertion> insertions) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int done = 0;
        for (Insertion i : insertions) {
            out.write(before, done, i.at() - done);
            out.writeBytes(i.bytes());
            done = i.at();
        }
        out.write(before, done, before.length - done);
        return out.toByteArray();
    }

    private DecisionNote note(Workspace target) {
        return notes.saveAndFlush(DecisionNote.builder().userId(ada.getId()).hostId(host)
                .sourceWorkspaceId(pilotage.getId()).targetWorkspaceId(target.getId()).messageId(UUID.randomUUID())
                .position(0).kind(DecisionNote.Kind.CORRECTION).body("Le blocage de la facturation est activé.")
                .oldValue("partiel").quote("on met activé").saidBy(DecisionNote.SaidBy.UTILISATEUR)
                .status(DecisionNote.Status.A_ECRIRE).saidAt(OffsetDateTime.now()).createdAt(OffsetDateTime.now())
                .build());
    }

    private User user() {
        return users.save(User.builder().email("ecrit-" + UUID.randomUUID() + "@example.com").emailVerified(true)
                .provider(AuthProvider.LOCAL).role(UserRole.ADMIN).build());
    }

    private Workspace subject(User owner, String name) {
        return workspaces.save(Workspace.builder().userId(owner.getId()).name(name).hostId(host).projectPath(name)
                .executionTarget(WorkspaceExecutionTarget.RUNNER).build());
    }
}
