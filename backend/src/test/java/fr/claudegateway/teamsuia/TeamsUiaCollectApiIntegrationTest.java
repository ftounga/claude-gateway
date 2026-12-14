package fr.claudegateway.teamsuia;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.OffsetDateTime;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import fr.claudegateway.atelier.AtelierMessage;
import fr.claudegateway.atelier.AtelierMessageRepository;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceExecutionTarget;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.auth.JwtService;
import fr.claudegateway.runner.host.RunnerHost;
import fr.claudegateway.runner.host.RunnerHostRepository;
import fr.claudegateway.user.AuthProvider;
import fr.claudegateway.user.User;
import fr.claudegateway.user.UserRepository;
import fr.claudegateway.user.UserRole;

/**
 * Bouton « Teams » du sujet (F-283 / SF-283-03) sur la base de test : état par sujet, collecte d'un poste hors
 * ligne ⇒ 409 lisible, isolation entre comptes, mémoire cloisonnée (table de la migration 283-03).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TeamsUiaCollectApiIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private RunnerHostRepository hostRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private TeamsUiaSentMessageRepository sentRepository;
    @Autowired private JwtService jwtService;
    @Autowired private TeamsUiaCollectionRepository collectionRepository;
    @Autowired private TeamsUiaCollectService collectService;
    @Autowired private AtelierMessageRepository messageRepository;

    private User ada;
    private String adaToken;
    private Workspace subject;
    private Workspace sandbox;
    /** F-299 / SF-299-03 — le terminal du poste, seul lieu du relevé des non lues. */
    private Workspace central;
    private String bobToken;
    private User bob;

    @BeforeEach
    void setUp() {
        ada = seedUser("ada-" + UUID.randomUUID() + "@example.com");
        adaToken = jwtService.generateToken(ada);
        RunnerHost host = RunnerHost.builder().userId(ada.getId()).name("EDENRED").rootName("dev").os("linux")
                .shell("posix").elevated(false).build();
        host.setRunnerCapabilities("files,teams-uia");
        host = hostRepository.save(host);
        subject = workspaceRepository.save(Workspace.builder().userId(ada.getId()).name("ER1J").hostId(host.getId())
                .projectPath("er1j").executionTarget(WorkspaceExecutionTarget.RUNNER).build());
        central = workspaceRepository.save(Workspace.builder().userId(ada.getId()).name("Terminal du poste")
                .hostId(host.getId()).projectPath("").hostTerminal(true)
                .executionTarget(WorkspaceExecutionTarget.RUNNER).build());
        sandbox = workspaceRepository.save(Workspace.builder().userId(ada.getId()).name("bac")
                .executionTarget(WorkspaceExecutionTarget.SANDBOX).build());
        bob = seedUser("bob-" + UUID.randomUUID() + "@example.com");
        bobToken = jwtService.generateToken(bob);
    }

    @Test
    void etatParSujet() throws Exception {
        mockMvc.perform(as(get(url(subject, "")), adaToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("OFFLINE"));
        mockMvc.perform(as(get(url(sandbox, "")), adaToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("NO_HOST"));
    }

    @Test
    void collecteSurPosteHorsLigneRefuseeLisiblement() throws Exception {
        mockMvc.perform(as(post(url(subject, "/collect")), adaToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(TeamsUiaService.MSG_OFFLINE));
        mockMvc.perform(as(post(url(sandbox, "/collect")), adaToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(TeamsUiaCollectService.NO_HOST));
    }

    /** F-298 / SF-298-01 — portée inconnue : 400 ; portée connue sur poste hors ligne : refus lisible (409). */
    @Test
    void porteeDeLaCollecte() throws Exception {
        mockMvc.perform(as(post(url(subject, "/collect?scope=tout")), adaToken)).andExpect(status().isBadRequest());
        mockMvc.perform(as(post(url(subject, "/collect?scope=last50")), adaToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(TeamsUiaService.MSG_OFFLINE));
        mockMvc.perform(as(post(url(subject, "/collect?scope=today")), bobToken)).andExpect(status().isNotFound());
    }

    /**
     * F-299 / SF-299-01 + SF-299-03 — liste et relevé des non lues : seulement depuis le terminal du poste ; refus
     * lisibles, cloisonnés par compte (404 avant la règle du central).
     */
    @Test
    void nonLuesCloisonneesEtRefusLisibles() throws Exception {
        mockMvc.perform(as(get(url(central, "/unread")), adaToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(TeamsUiaService.MSG_OFFLINE));
        mockMvc.perform(as(post(url(central, "/collect?scope=unread")), adaToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(TeamsUiaService.MSG_OFFLINE));
        for (Workspace notCentral : new Workspace[] {subject, sandbox}) {
            mockMvc.perform(as(get(url(notCentral, "/unread")), adaToken))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.error").value("unread_central_only"))
                    .andExpect(jsonPath("$.message").value(TeamsUiaCollectService.UNREAD_CENTRAL_ONLY));
            mockMvc.perform(as(post(url(notCentral, "/collect?scope=unread")), adaToken))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.error").value("unread_central_only"));
        }
        // Les portées F-298 restent offertes dans un sujet.
        mockMvc.perform(as(post(url(subject, "/collect?scope=last_read")), adaToken))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(TeamsUiaService.MSG_OFFLINE));
        mockMvc.perform(as(get(url(subject, "/unread")), bobToken)).andExpect(status().isNotFound());
        mockMvc.perform(as(post(url(subject, "/collect?scope=unread")), bobToken)).andExpect(status().isNotFound());
        mockMvc.perform(as(get(url(central, "/unread")), bobToken)).andExpect(status().isNotFound());
    }

    /**
     * F-303 / SF-303-01 — « Déposer dans Teams » : le bouton n'est pas offert sur un poste hors ligne ; le dépôt est
     * refusé lisiblement (409) ; un autre compte n'atteint ni le sujet ni le message (404).
     */
    @Test
    void depotCloisonneEtRefusLisibles() throws Exception {
        AtelierMessage reply = messageRepository.save(AtelierMessage.builder().workspaceId(subject.getId())
                .userId(ada.getId()).role("ASSISTANT")
                .content("```message\nÀ : Monica Dupont\n\nBonjour Monica, peux-tu valider ?\n```\n").build());
        String body = "{\"messageId\":\"" + reply.getId() + "\",\"blockIndex\":0}";
        mockMvc.perform(as(get(url(subject, "")), adaToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.deposit").value(false));
        mockMvc.perform(as(post(url(subject, "/deposit")), adaToken)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(TeamsUiaService.MSG_OFFLINE));
        mockMvc.perform(as(post(url(subject, "/deposit")), bobToken)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isNotFound());
        // Le message d'Ada déposé depuis un autre sujet d'Ada : introuvable.
        mockMvc.perform(as(post(url(central, "/deposit")), adaToken)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isNotFound());
    }

    @Test
    void unAutreCompteNAtteintNiLeSujetNiSaMemoire() throws Exception {
        mockMvc.perform(as(get(url(subject, "")), bobToken)).andExpect(status().isNotFound());
        mockMvc.perform(as(post(url(subject, "/collect")), bobToken)).andExpect(status().isNotFound());

        sentRepository.save(TeamsUiaSentMessage.builder().id(UUID.randomUUID()).userId(ada.getId())
                .workspaceId(subject.getId()).conversationKey("david martin").messageId("17")
                .sentAt(OffsetDateTime.now()).build());
        assertThat(sentRepository.findMessageIds(ada.getId(), subject.getId(), "david martin")).containsExactly("17");
        assertThat(sentRepository.findMessageIds(UUID.randomUUID(), subject.getId(), "david martin")).isEmpty();
        assertThat(sentRepository.findMessageIds(ada.getId(), sandbox.getId(), "david martin")).isEmpty();
    }

    /** F-285 / SF-285-01 — une collecte n'est atteinte que par son compte et dans son sujet ; envoyée, elle se ferme. */
    @Test
    void collecteCloisonneeEtFermeeApresEnvoi() throws Exception {
        TeamsUiaCollection row = seedCollection(ada.getId(), subject.getId());
        String cancel = url(subject, "/collections/" + row.getId());
        mockMvc.perform(as(delete(cancel), bobToken)).andExpect(status().isNotFound());
        mockMvc.perform(as(post(cancel + "/include-all"), bobToken)).andExpect(status().isNotFound());
        mockMvc.perform(as(delete(url(sandbox, "/collections/" + row.getId())), adaToken))
                .andExpect(status().isNotFound());

        // L'envoi (réel, en base) consomme les messages sélectionnés et ferme la collecte.
        assertThat(collectService.commit(bob.getId(), subject.getId(), row.getId())).isFalse();
        assertThat(collectService.commit(ada.getId(), subject.getId(), row.getId())).isTrue();
        assertThat(collectionRepository.findById(row.getId()).orElseThrow().getStatus())
                .isEqualTo(TeamsUiaCollection.STATUS_SENT);
        assertThat(sentRepository.findMessageIds(ada.getId(), subject.getId(), "david martin"))
                .containsExactly("m2");
        mockMvc.perform(as(delete(cancel), adaToken)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(TeamsUiaCollectService.CLOSED));

        // Une autre collecte s'annule : rien n'est consommé.
        TeamsUiaCollection other = seedCollection(ada.getId(), subject.getId());
        mockMvc.perform(as(delete(url(subject, "/collections/" + other.getId())), adaToken))
                .andExpect(status().isNoContent());
        assertThat(collectionRepository.findById(other.getId()).orElseThrow().getStatus())
                .isEqualTo(TeamsUiaCollection.STATUS_CANCELLED);
    }

    /** F-285 / SF-285-01 (D3) — le sujet habituel d'une conversation ne sort jamais du compte. */
    @Test
    void sujetHabituelCloisonneParCompte() {
        Workspace facturation = workspaceRepository.save(Workspace.builder().userId(ada.getId()).name("Facturation")
                .hostId(subject.getHostId()).projectPath("fact").executionTarget(WorkspaceExecutionTarget.RUNNER)
                .build());
        sentRepository.save(TeamsUiaSentMessage.builder().id(UUID.randomUUID()).userId(ada.getId())
                .workspaceId(facturation.getId()).conversationKey("naima k").messageId("1")
                .sentAt(OffsetDateTime.now()).build());
        assertThat(collectService.usualSubject(ada.getId(), "naima k", subject.getId()))
                .isEqualTo(new TeamsUiaCollectService.UsualSubject(facturation.getId(), "Facturation"));
        assertThat(collectService.usualSubject(ada.getId(), "naima k", facturation.getId())).isNull();
        assertThat(collectService.usualSubject(bob.getId(), "naima k", subject.getId())).isNull();
    }

    /** F-285 / SF-285-01 (D4) — l'historique du fil rend la carte du message ; un autre compte n'y lit rien. */
    @Test
    void lHistoriqueRendLaCarteDuMessage() throws Exception {
        TeamsUiaCollection row = seedCollection(ada.getId(), subject.getId());
        collectService.commit(ada.getId(), subject.getId(), row.getId());
        messageRepository.save(AtelierMessage.builder().workspaceId(subject.getId()).userId(ada.getId())
                .role("USER").content(row.getBlock()).teamsCollectionId(row.getId()).build());

        mockMvc.perform(as(get("/api/workspaces/" + subject.getId() + "/chat"), adaToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].content").value(row.getBlock()))
                .andExpect(jsonPath("$[0].teams.title").value("David Martin"))
                .andExpect(jsonPath("$[0].teams.messages.length()").value(1))
                .andExpect(jsonPath("$[0].teams.messages[0].text").value("Le ticket bloque."));
        mockMvc.perform(as(get("/api/workspaces/" + subject.getId() + "/chat"), bobToken))
                .andExpect(status().isNotFound());
        assertThat(collectService.cards(bob.getId(), subject.getId(), java.util.List.of(row.getId()))).isEmpty();
    }

    private TeamsUiaCollection seedCollection(UUID userId, UUID workspaceId) {
        String messages = "[{\"id\":\"m1\",\"author\":\"David Martin\",\"mine\":false,\"text\":\"Ancien\","
                + "\"links\":[],\"hasImage\":false,\"fresh\":false},"
                + "{\"id\":\"m2\",\"author\":\"David Martin\",\"mine\":false,\"time\":\"02/12 10:39\","
                + "\"text\":\"Le ticket bloque.\",\"links\":[],\"hasImage\":false,\"fresh\":true}]";
        return collectionRepository.save(TeamsUiaCollection.builder().id(UUID.randomUUID()).userId(userId)
                .workspaceId(workspaceId).conversationKey("david martin").title("David Martin")
                .origin(TeamsUiaCollection.ORIGIN_SUBJECT).status(TeamsUiaCollection.STATUS_PREVIEW)
                .newCount(1).totalCount(2).messagesJson(messages)
                .block("Conversation Teams « David Martin » — 1 nouveau message\n— David Martin, 02/12 10:39 :\n"
                        + "Le ticket bloque.")
                .createdAt(OffsetDateTime.now()).build());
    }

    private User seedUser(String email) {
        return userRepository.save(User.builder().email(email).emailVerified(true)
                .provider(AuthProvider.LOCAL).role(UserRole.ADMIN).build());
    }

    private static String url(Workspace workspace, String suffix) {
        return "/api/workspaces/" + workspace.getId() + "/teams-uia" + suffix;
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, String token) {
        return request.contextPath("/api").header("Authorization", "Bearer " + token);
    }
}
