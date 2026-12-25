package fr.claudegateway.atelier.decisions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import fr.claudegateway.ai.AIProvider;
import fr.claudegateway.ai.AIProviderException;
import fr.claudegateway.ai.ChatCompletionRequest;
import fr.claudegateway.ai.ChatCompletionResult;
import fr.claudegateway.atelier.AtelierMessage;
import fr.claudegateway.atelier.AtelierMessageRepository;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceExecutionTarget;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.auth.JwtService;
import fr.claudegateway.shared.jobs.AsyncJobHandler;
import fr.claudegateway.shared.jobs.AsyncJobQueue;
import fr.claudegateway.user.AuthProvider;
import fr.claudegateway.user.User;
import fr.claudegateway.user.UserRepository;
import fr.claudegateway.user.UserRole;

/** F-311 / SF-311-01 — de la réponse persistée à la note en base, puis à l'écran ; et l'isolation entre comptes. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DecisionNotesIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository users;
    @Autowired private WorkspaceRepository workspaces;
    @Autowired private AtelierMessageRepository messages;
    @Autowired private DecisionNoteRepository notes;
    @Autowired private DecisionDetectJobHandler handler;
    @Autowired private DecisionNotesPurger purger;
    @Autowired private JwtService jwt;
    @MockitoBean private AIProvider provider;

    private final UUID host = UUID.randomUUID();
    private User ada;
    private Workspace pilotage;
    private Workspace facturation;

    @BeforeEach
    void setUp() {
        ada = user("ada");
        pilotage = subject(ada, "pilotage", host);
        facturation = subject(ada, "facturation", host);
    }

    @Test
    @DisplayName("une décision sur un autre sujet du poste se range sur ce sujet ; rejouer n'ajoute rien")
    void decisionGoesToItsSubject() throws Exception {
        say(ada, pilotage, "USER", "Bonjour");
        say(ada, pilotage, "ASSISTANT", "Je propose « partiel ».");
        say(ada, pilotage, "USER", "Pour la facturation on met activé, pas partiel.");
        UUID reply = say(ada, pilotage, "ASSISTANT", "C'est corrigé.");
        answers(note("facturation", "on met activé, pas partiel"));

        AsyncJobHandler.Outcome outcome = handler.handle(job(ada, reply));

        assertThat(outcome.kind()).isEqualTo(AsyncJobHandler.Outcome.Kind.DONE);
        assertThat(outcome.costUsd()).isGreaterThan(BigDecimal.ZERO);
        assertThat(notesOf(ada, pilotage)).singleElement().satisfies(n -> {
            assertThat(n.getTargetWorkspaceId()).isEqualTo(facturation.getId());
            assertThat(n.getStatus()).isEqualTo(DecisionNote.Status.A_ECRIRE);
            assertThat(n.isDoubtful()).isFalse();
            assertThat(n.getHostId()).isEqualTo(host);
        });

        handler.handle(job(ada, reply));
        assertThat(notesOf(ada, pilotage)).hasSize(1);
        verify(provider, times(1)).complete(any(ChatCompletionRequest.class));

        mockMvc.perform(get("/api/workspaces/{id}/messages/decision-notes", pilotage.getId()).contextPath("/api")
                        .header("Authorization", bearer(ada)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].messageId").value(reply.toString()))
                .andExpect(jsonPath("$[0].subject").value("facturation"))
                .andExpect(jsonPath("$[0].oldValue").value("partiel"))
                .andExpect(jsonPath("$[0].status").value("A_ECRIRE"));
        mockMvc.perform(get("/api/workspaces/{id}/messages/decision-notes", pilotage.getId()).contextPath("/api")
                .header("Authorization", bearer(user("bob")))).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("la citation prise dans la réponse précédente ne prouve rien")
    void previousReplyProvesNothing() {
        say(ada, pilotage, "USER", "Bonjour");
        say(ada, pilotage, "ASSISTANT", "On met activé, pas partiel.");
        say(ada, pilotage, "USER", "Je regarde.");
        UUID reply = say(ada, pilotage, "ASSISTANT", "D'accord.");
        answers(note("facturation", "on met activé, pas partiel"));

        handler.handle(job(ada, reply));

        assertThat(notesOf(ada, pilotage)).isEmpty();
    }

    @Test
    @DisplayName("isolation : ni l'échange, ni le sujet, ni la purge d'un compte n'en touchent un autre")
    void isolation() {
        User bob = user("bob");
        Workspace bobTerminal = subject(bob, "pilotage", host);
        subject(bob, "secret-de-bob", host);
        say(bob, bobTerminal, "USER", "Pour la facturation on met activé, pas partiel.");
        UUID bobReply = say(bob, bobTerminal, "ASSISTANT", "Fait.");
        answers(note("facturation", "on met activé, pas partiel"));

        assertThat(handler.handle(job(ada, bobReply)).kind()).isEqualTo(AsyncJobHandler.Outcome.Kind.DROP);
        verify(provider, never()).complete(any(ChatCompletionRequest.class));

        // Chez Bob, « facturation » n'existe pas : la note reste au terminal, douteuse, jamais chez Ada.
        handler.handle(job(bob, bobReply));
        assertThat(notesOf(bob, bobTerminal)).singleElement().satisfies(n -> {
            assertThat(n.getTargetWorkspaceId()).isEqualTo(bobTerminal.getId());
            assertThat(n.isDoubtful()).isTrue();
        });
        purger.purgeUser(ada.getId());
        assertThat(notesOf(bob, bobTerminal)).hasSize(1);
        purger.purgeUser(bob.getId());
        assertThat(notesOf(bob, bobTerminal)).isEmpty();
    }

    @Test
    @DisplayName("tour automatique ou terminal hébergé : aucun appel ; fournisseur en panne ou réponse coupée : réessai")
    void skippedAndRetried() {
        say(ada, pilotage, "USER", "Routine lancée sans écran ouvert : fais le point.");
        UUID automatic = say(ada, pilotage, "ASSISTANT", "Fait.");
        assertThat(handler.handle(job(ada, automatic)).kind()).isEqualTo(AsyncJobHandler.Outcome.Kind.DROP);

        Workspace hosted = workspaces.save(Workspace.builder().userId(ada.getId()).name("hébergé")
                .executionTarget(WorkspaceExecutionTarget.SANDBOX).build());
        say(ada, hosted, "USER", "On met activé.");
        UUID hostedReply = say(ada, hosted, "ASSISTANT", "Fait.");
        assertThat(handler.handle(job(ada, hostedReply)).kind()).isEqualTo(AsyncJobHandler.Outcome.Kind.DROP);
        verify(provider, never()).complete(any(ChatCompletionRequest.class));

        say(ada, pilotage, "USER", "On met activé, pas partiel.");
        UUID reply = say(ada, pilotage, "ASSISTANT", "Fait.");
        when(provider.complete(any(ChatCompletionRequest.class))).thenThrow(new AIProviderException("panne", null));
        assertThatThrownBy(() -> handler.handle(job(ada, reply))).isInstanceOf(AIProviderException.class);
        reset(provider);
        when(provider.complete(any(ChatCompletionRequest.class)))
                .thenReturn(new ChatCompletionResult("{\"notes\":[]}", "claude-opus-5-5", 10, 10, 0, 0, true));
        assertThatThrownBy(() -> handler.handle(job(ada, reply))).isInstanceOf(IllegalStateException.class);
        assertThat(notesOf(ada, pilotage)).isEmpty();
    }

    // ---- outillage ----

    private void answers(String note) {
        when(provider.complete(any(ChatCompletionRequest.class))).thenReturn(new ChatCompletionResult(
                "{\"notes\":[" + note + "]}", "claude-opus-5-5", 1_000, 100));
    }

    private static String note(String subject, String quote) {
        return "{\"type\":\"CORRECTION\",\"sujet\":\"" + subject + "\",\"sujet_certain\":true,\"texte\":"
                + "\"La facturation est activée.\",\"ancienne_valeur\":\"partiel\",\"source\":\"UTILISATEUR\","
                + "\"citation\":\"" + quote + "\"}";
    }

    private List<DecisionNote> notesOf(User owner, Workspace terminal) {
        return notes.findTop200ByUserIdAndSourceWorkspaceIdOrderBySaidAtDescPositionAsc(owner.getId(),
                terminal.getId());
    }

    private static AsyncJobQueue.Job job(User owner, UUID reply) {
        return new AsyncJobQueue.Job(UUID.randomUUID(), owner.getId(), DecisionDetectJobHandler.KIND, 100,
                reply.toString(), null, 1, 8, Instant.now());
    }

    private UUID say(User owner, Workspace terminal, String role, String content) {
        try {
            Thread.sleep(2); // deux messages ne portent jamais le même instant
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return messages.saveAndFlush(AtelierMessage.builder().userId(owner.getId()).workspaceId(terminal.getId())
                .role(role).content(content).build()).getId();
    }

    private User user(String name) {
        return users.save(User.builder().email(name + "-" + UUID.randomUUID() + "@example.com").emailVerified(true)
                .provider(AuthProvider.LOCAL).role(UserRole.ADMIN).build());
    }

    private Workspace subject(User owner, String name, UUID hostId) {
        return workspaces.save(Workspace.builder().userId(owner.getId()).name(name).hostId(hostId).projectPath(name)
                .executionTarget(WorkspaceExecutionTarget.RUNNER).build());
    }

    private String bearer(User owner) {
        return "Bearer " + jwt.generateToken(owner);
    }
}
