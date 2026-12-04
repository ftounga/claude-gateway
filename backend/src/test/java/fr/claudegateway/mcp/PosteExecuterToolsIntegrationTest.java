package fr.claudegateway.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema.CallToolRequest;
import io.modelcontextprotocol.spec.McpSchema.CallToolResult;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceExecutionTarget;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.runner.command.HostCommand;
import fr.claudegateway.runner.command.HostCommandOrigin;
import fr.claudegateway.runner.command.HostCommandRepository;
import fr.claudegateway.runner.host.RunnerHost;
import fr.claudegateway.runner.host.RunnerHostService;
import fr.claudegateway.user.AuthProvider;
import fr.claudegateway.user.User;
import fr.claudegateway.user.UserRepository;
import fr.claudegateway.user.UserRole;

/**
 * Outils MCP de la file de commandes (F-284 / SF-284-03), joués avec le client officiel du SDK MCP contre le
 * serveur embarqué : découverte, périmètre {@code postes:executer}, isolation, approbation jamais accordée.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class PosteExecuterToolsIntegrationTest {

    @LocalServerPort
    private int port;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private RunnerHostService hostService;
    @Autowired
    private WorkspaceRepository workspaceRepository;
    @Autowired
    private HostCommandRepository commandRepository;
    @Autowired
    private com.nimbusds.jose.jwk.source.JWKSource<com.nimbusds.jose.proc.SecurityContext> jwkSource;
    @Autowired
    private McpResourceProperties resourceProperties;

    private McpAccessTokens accessTokens;
    private User userA;
    private User userB;
    private RunnerHost hostA;
    private RunnerHost hostB;

    @BeforeEach
    void setUp() {
        accessTokens = new McpAccessTokens(jwkSource);
        userA = seedAdmin("alice");
        userB = seedAdmin("bob");
        hostA = hostService.create(userA.getId(), "Poste d'Alice");
        hostB = hostService.create(userB.getId(), "Poste de Bob");
        // Le terminal du poste d'Alice, porte armée : toute commande sans projet y demande l'approbation.
        workspaceRepository.save(Workspace.builder().userId(userA.getId()).name("Terminal du poste")
                .hostId(hostA.getId()).projectPath("").executionTarget(WorkspaceExecutionTarget.RUNNER)
                .hostTerminal(true).agentAskBeforeBash(true).build());
    }

    @Test
    void lesDeuxOutilsSontListesEtAucunNApprouve() {
        try (McpSyncClient client = client(token(userA, List.of("postes:executer")))) {
            client.initialize();
            List<String> names = client.listTools().tools().stream().map(t -> t.name()).toList();
            assertThat(names).contains("poste_executer", "poste_execution_suivre");
            assertThat(names.stream().filter(n -> n.startsWith("poste_")).toList())
                    .noneMatch(n -> n.matches(".*(approuv|autoris|accord|grant|confirm).*"));
        }
    }

    @Test
    void sansLePerimetreRienNEstDepose() {
        try (McpSyncClient client = client(token(userA, List.of("postes:lire")))) {
            client.initialize();
            CallToolResult result = call(client, "poste_executer",
                    Map.of("host_id", hostA.getId().toString(), "command", "hostname", "attendre_s", 0));
            assertThat(result.isError()).isTrue();
            assertThat(text(result)).contains("postes:executer");
        }
        assertThat(commandRepository.findByUserIdAndHostIdOrderByCreatedAtDesc(userA.getId(), hostA.getId(), org.springframework.data.domain.Pageable.unpaged()))
                .isEmpty();
    }

    @Test
    void uneCommandeAApprouverAttendLHumainEtSeSuit() {
        try (McpSyncClient client = client(token(userA, List.of("postes:executer")))) {
            client.initialize();
            CallToolResult result = call(client, "poste_executer", Map.of("host_id", hostA.getId().toString(),
                    "command", "Get-Date", "shell", "powershell", "attendre_s", 0));
            assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);
            Map<String, Object> structured = structured(result);
            assertThat(structured.get("status")).isEqualTo("EN_ATTENTE_APPROBATION");
            assertThat(structured.get("grantable_here")).isEqualTo(false);
            assertThat(String.valueOf(structured.get("app_link"))).endsWith("/postes");

            String id = String.valueOf(structured.get("execution_id"));
            HostCommand stored = commandRepository.findById(UUID.fromString(id)).orElseThrow();
            assertThat(stored.getOrigin()).isEqualTo(HostCommandOrigin.MCP);
            assertThat(stored.getShell()).isEqualTo("powershell");

            CallToolResult followed = call(client, "poste_execution_suivre",
                    Map.of("execution_id", id, "attendre_s", 0));
            assertThat(followed.isError()).isNotEqualTo(Boolean.TRUE);
            assertThat(structured(followed).get("status")).isEqualTo("EN_ATTENTE_APPROBATION");
        }
    }

    @Test
    void lePosteEtLesCommandesDAutruiSontHorsDePortee() {
        String aliceCommand;
        try (McpSyncClient client = client(token(userA, List.of("postes:executer")))) {
            client.initialize();
            aliceCommand = String.valueOf(structured(call(client, "poste_executer",
                    Map.of("host_id", hostA.getId().toString(), "command", "hostname", "attendre_s", 0)))
                    .get("execution_id"));
        }
        try (McpSyncClient client = client(token(userB, List.of("postes:executer")))) {
            client.initialize();
            CallToolResult onAliceHost = call(client, "poste_executer",
                    Map.of("host_id", hostA.getId().toString(), "command", "hostname", "attendre_s", 0));
            assertThat(onAliceHost.isError()).isTrue();
            assertThat(text(onAliceHost)).contains("pas accessible");

            CallToolResult followAlice = call(client, "poste_execution_suivre",
                    Map.of("execution_id", aliceCommand, "attendre_s", 0));
            assertThat(followAlice.isError()).isTrue();
            assertThat(text(followAlice)).contains("introuvable");
        }
        assertThat(commandRepository.findByUserIdAndHostIdOrderByCreatedAtDesc(userB.getId(), hostA.getId(), org.springframework.data.domain.Pageable.unpaged()))
                .isEmpty();
    }

    @Test
    void lesErreursDeSaisieRestentDesErreursDOutil() {
        try (McpSyncClient client = client(token(userA, List.of("postes:executer")))) {
            client.initialize();
            CallToolResult blank = call(client, "poste_executer",
                    Map.of("host_id", hostA.getId().toString(), "command", "  ", "attendre_s", 0));
            assertThat(blank.isError()).isTrue();
            CallToolResult badShell = call(client, "poste_executer", Map.of("host_id", hostA.getId().toString(),
                    "command", "ls", "shell", "zsh", "attendre_s", 0));
            assertThat(badShell.isError()).isTrue();
        }
    }

    private User seedAdmin(String name) {
        return userRepository.save(User.builder()
                .email(name + "-" + UUID.randomUUID() + "@example.com").emailVerified(true)
                .provider(AuthProvider.LOCAL).role(UserRole.ADMIN).build());
    }

    private String token(User user, List<String> scopes) {
        return accessTokens.forUser(user.getId(), resourceProperties.resource(), scopes);
    }

    private McpSyncClient client(String token) {
        Consumer<java.net.http.HttpRequest.Builder> auth = b -> b.header("Authorization", "Bearer " + token);
        HttpClientStreamableHttpTransport transport = HttpClientStreamableHttpTransport
                .builder("http://localhost:" + port)
                .endpoint("/api/mcp")
                .customizeRequest(auth)
                .build();
        return McpClient.sync(transport).build();
    }

    private CallToolResult call(McpSyncClient client, String name, Map<String, Object> args) {
        return client.callTool(CallToolRequest.builder().name(name).arguments(args).build());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> structured(CallToolResult result) {
        return (Map<String, Object>) result.structuredContent();
    }

    private static String text(CallToolResult result) {
        StringBuilder sb = new StringBuilder();
        result.content().forEach(c -> sb.append(c.toString()));
        return sb.toString();
    }
}
