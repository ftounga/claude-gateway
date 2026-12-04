package fr.claudegateway.runner.command;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceExecutionTarget;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.auth.JwtService;
import fr.claudegateway.mcp.McpAccessTokens;
import fr.claudegateway.mcp.McpResourceProperties;
import fr.claudegateway.runner.audit.RunnerAuditRepository;
import fr.claudegateway.runner.host.RunnerHost;
import fr.claudegateway.runner.host.RunnerHostRepository;
import fr.claudegateway.user.AuthProvider;
import fr.claudegateway.user.User;
import fr.claudegateway.user.UserRepository;
import fr.claudegateway.user.UserRole;

/**
 * API de la file de commandes du poste (F-284 / SF-284-02), de bout en bout sur la base de test : dépôt,
 * lecture, liste, approbation / refus / annulation, isolation entre comptes, droit Forge, jeton MCP refusé.
 * Aucun runner n'est connecté : une commande autorisée reste en file avec son motif d'attente.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class HostCommandApiIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private RunnerHostRepository hostRepository;
    @Autowired private RunnerAuditRepository auditRepository;
    @Autowired private HostCommandRepository commandRepository;
    @Autowired private JwtService jwtService;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private com.nimbusds.jose.jwk.source.JWKSource<com.nimbusds.jose.proc.SecurityContext> jwkSource;
    @Autowired private McpResourceProperties resourceProperties;

    private User ada;
    private String adaToken;
    private RunnerHost adaHost;
    private Workspace openProject;
    private String bobToken;
    private RunnerHost bobHost;
    private String noraToken;

    @BeforeEach
    void setUp() {
        ada = seedUser("ada-" + UUID.randomUUID() + "@example.com", UserRole.ADMIN);
        adaToken = jwtService.generateToken(ada);
        adaHost = seedHost(ada.getId(), "PC-ADA");
        openProject = workspaceRepository.save(Workspace.builder().userId(ada.getId()).name("diag")
                .hostId(adaHost.getId()).projectPath("diag").executionTarget(WorkspaceExecutionTarget.RUNNER)
                .agentAskBeforeBash(false).build());
        // Le terminal du poste, porte armée par l'utilisateur : par défaut (migration 077) elle ne l'est pas, et
        // la file suit alors la même politique que l'Atelier (ALLOW). On l'arme ici pour éprouver l'approbation.
        workspaceRepository.save(Workspace.builder().userId(ada.getId()).name("Terminal du poste")
                .hostId(adaHost.getId()).projectPath("").executionTarget(WorkspaceExecutionTarget.RUNNER)
                .hostTerminal(true).agentAskBeforeBash(true).build());
        User bob = seedUser("bob-" + UUID.randomUUID() + "@example.com", UserRole.ADMIN);
        bobToken = jwtService.generateToken(bob);
        bobHost = seedHost(bob.getId(), "PC-BOB");
        User nora = seedUser("nora-" + UUID.randomUUID() + "@example.com", UserRole.USER);
        noraToken = jwtService.generateToken(nora);
    }

    @Test
    void deposerSurUnProjetSansPorteMetEnFileEtLaLectureDitPourquoiElleAttend() throws Exception {
        JsonNode created = submit(adaToken, adaHost, "{\"command\":\"Get-Date\",\"shell\":\"powershell\","
                + "\"projectId\":\"" + openProject.getId() + "\",\"timeoutSeconds\":30}", 201);
        assertThat(created.path("status").asText()).isEqualTo("EN_ATTENTE");
        assertThat(created.path("shell").asText()).isEqualTo("powershell");
        assertThat(created.path("origin").asText()).isEqualTo("REST");

        mockMvc.perform(as(get(url(adaHost, "/" + created.path("id").asText())), adaToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("EN_ATTENTE"));
        mockMvc.perform(as(get(url(adaHost, "")), adaToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(created.path("id").asText()));
    }

    @Test
    void sansProjetLeTerminalDuPosteDemandeUneApprobationQueSeulLHumainDonne() throws Exception {
        JsonNode created = submit(adaToken, adaHost, "{\"command\":\"hostname\"}", 201);
        String id = created.path("id").asText();
        assertThat(created.path("status").asText()).isEqualTo("EN_ATTENTE_APPROBATION");

        mockMvc.perform(as(post(url(adaHost, "/" + id + "/approve")), adaToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("EN_ATTENTE"));
        mockMvc.perform(as(post(url(adaHost, "/" + id + "/approve")), adaToken)).andExpect(status().isConflict());
        mockMvc.perform(as(post(url(adaHost, "/" + id + "/cancel")), adaToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ANNULEE"));
    }

    @Test
    void refuserUneDemandeLaClotEtLeJournalLeTrace() throws Exception {
        String id = submit(adaToken, adaHost, "{\"command\":\"whoami\"}", 201).path("id").asText();
        mockMvc.perform(as(post(url(adaHost, "/" + id + "/deny")), adaToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REFUSEE"));
        assertThat(auditRepository.findAll()).anyMatch(a -> ("hc-" + id).equals(a.getCallId())
                && HostCommandService.AUDIT_TOOL.equals(a.getTool()) && "DENIED".equals(a.getOutcome()));
    }

    @Test
    void lesErreursDeSaisieSontDes400() throws Exception {
        submit(adaToken, adaHost, "{\"command\":\"   \"}", 400);
        submit(adaToken, adaHost, "{\"command\":\"ls\",\"shell\":\"zsh\"}", 400);
        submit(adaToken, adaHost, "{\"command\":\"ls\",\"projectId\":\"" + UUID.randomUUID() + "\"}", 404);
    }

    @Test
    void unAutreCompteNeVoitNiNeTrancheRien() throws Exception {
        String id = submit(adaToken, adaHost, "{\"command\":\"hostname\"}", 201).path("id").asText();

        submit(bobToken, adaHost, "{\"command\":\"hostname\"}", 404);
        mockMvc.perform(as(get(url(adaHost, "")), bobToken)).andExpect(status().isNotFound());
        mockMvc.perform(as(get(url(adaHost, "/" + id)), bobToken)).andExpect(status().isNotFound());
        mockMvc.perform(as(get(url(bobHost, "/" + id)), bobToken)).andExpect(status().isNotFound());
        mockMvc.perform(as(post(url(bobHost, "/" + id + "/approve")), bobToken)).andExpect(status().isNotFound());
        assertThat(commandRepository.findById(UUID.fromString(id)).orElseThrow().getStatus())
                .isEqualTo(HostCommandStatus.EN_ATTENTE_APPROBATION);
    }

    @Test
    void sansDroitForgeLaFileEstFermee() throws Exception {
        mockMvc.perform(as(post(url(adaHost, "")), noraToken).contentType(MediaType.APPLICATION_JSON)
                .content("{\"command\":\"ls\"}")).andExpect(status().isForbidden());
    }

    @Test
    void unJetonMcpNAtteintPasLaFile() throws Exception {
        String id = submit(adaToken, adaHost, "{\"command\":\"hostname\"}", 201).path("id").asText();
        String mcpToken = new McpAccessTokens(jwkSource)
                .forUser(ada.getId(), resourceProperties.resource(), List.of("postes:lire", "postes:agir"));

        int code = mockMvc.perform(as(post(url(adaHost, "/" + id + "/approve")), mcpToken))
                .andReturn().getResponse().getStatus();
        assertThat(code).isIn(401, 403);
        assertThat(commandRepository.findById(UUID.fromString(id)).orElseThrow().getStatus())
                .isEqualTo(HostCommandStatus.EN_ATTENTE_APPROBATION);
    }

    // ------------------------------------------------------------------ outils

    private JsonNode submit(String token, RunnerHost host, String body, int expected) throws Exception {
        String response = mockMvc.perform(as(post(url(host, "")), token)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().is(expected)).andReturn().getResponse().getContentAsString();
        return response.isBlank() ? objectMapper.createObjectNode() : objectMapper.readTree(response);
    }

    private User seedUser(String email, UserRole role) {
        return userRepository.save(User.builder().email(email).emailVerified(true)
                .provider(AuthProvider.LOCAL).role(role).build());
    }

    private RunnerHost seedHost(UUID userId, String name) {
        return hostRepository.save(RunnerHost.builder().userId(userId).name(name).rootName("dev")
                .os("windows").shell("posix").elevated(false).build());
    }

    private static String url(RunnerHost host, String suffix) {
        return "/api/runner-hosts/" + host.getId() + "/commands" + suffix;
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, String token) {
        return request.contextPath("/api").header("Authorization", "Bearer " + token);
    }
}
