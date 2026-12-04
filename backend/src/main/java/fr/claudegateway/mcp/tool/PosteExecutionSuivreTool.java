package fr.claudegateway.mcp.tool;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Component;

import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import io.modelcontextprotocol.spec.McpSchema.ToolAnnotations;

import fr.claudegateway.mcp.McpCallContext;
import fr.claudegateway.mcp.McpHostAccess;
import fr.claudegateway.mcp.McpResourceProperties;
import fr.claudegateway.mcp.McpScopes;
import fr.claudegateway.mcp.McpToolProvider;
import fr.claudegateway.mcp.McpToolSupport;
import fr.claudegateway.runner.command.HostCommand;
import fr.claudegateway.runner.command.HostCommandService;

/**
 * Outil MCP {@code poste_execution_suivre} (F-284 / SF-284-03) : relit une commande de la file du poste —
 * statut, sortie, code de sortie — en attendant au plus {@code attendre_s} qu'elle finisse. Lecture seule ;
 * cloisonnement {@code user_id} et accès poste par poste. N'approuve rien.
 */
@Component
public class PosteExecutionSuivreTool implements McpToolProvider {

    static final String NAME = "poste_execution_suivre";

    private final HostCommandService commands;
    private final McpHostAccess hostAccess;
    private final McpResourceProperties resourceProperties;
    private final McpToolSupport support;

    public PosteExecutionSuivreTool(HostCommandService commands, McpHostAccess hostAccess,
            McpResourceProperties resourceProperties, McpToolSupport support) {
        this.commands = commands;
        this.hostAccess = hostAccess;
        this.resourceProperties = resourceProperties;
        this.support = support;
    }

    @Override
    public SyncToolSpecification specification() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("execution_id", McpToolSupport.property("string",
                "Identifiant rendu par poste_executer."));
        properties.put("attendre_s", McpToolSupport.property("integer",
                "Facultatif : attendre la fin au plus tant de secondes (0 à 50, défaut 30)."));
        Tool tool = Tool.builder()
                .name(NAME)
                .title("Suivre une commande d'un poste")
                .description("Relit une commande déposée par poste_executer : statut, sortie exacte, code "
                        + "de sortie, durée, ou pourquoi elle attend. Lecture seule.")
                .inputSchema(McpToolSupport.objectSchema(properties, List.of("execution_id")))
                .annotations(new ToolAnnotations("Suivre une commande d'un poste",
                        Boolean.TRUE, Boolean.FALSE, Boolean.TRUE, Boolean.FALSE, Boolean.FALSE))
                .build();

        return SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    McpCallContext ctx = McpCallContext.require(exchange);
                    if (!ctx.hasScope(McpScopes.POSTES_EXECUTER)) {
                        return support.deniedScope(McpScopes.POSTES_EXECUTER);
                    }
                    UUID id = McpToolSupport.parseUuid(request.arguments().get("execution_id"));
                    if (id == null) {
                        return support.error("execution_id manquant ou invalide (UUID attendu).");
                    }
                    Optional<HostCommand> found = commands.find(ctx.user().id(), id);
                    if (found.isEmpty()) {
                        return support.error("Commande introuvable.");
                    }
                    if (!hostAccess.canAccess(ctx, found.get().getHostId())) {
                        return support.deniedHost();
                    }
                    int wait = PosteCommandeToolSupport.waitSeconds(request.arguments().get("attendre_s"));
                    HostCommand current = commands.await(ctx.user().id(), id, wait * 1000L).orElse(found.get());
                    return PosteCommandeToolSupport.render(current, support, resourceProperties);
                })
                .build();
    }
}
