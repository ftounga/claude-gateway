package fr.claudegateway.mcp.tool;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;

import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema.Tool;
import io.modelcontextprotocol.spec.McpSchema.ToolAnnotations;

import fr.claudegateway.mcp.McpCallContext;
import fr.claudegateway.mcp.McpHostAccess;
import fr.claudegateway.mcp.McpResourceProperties;
import fr.claudegateway.mcp.McpScopes;
import fr.claudegateway.mcp.McpTerminalAccess;
import fr.claudegateway.mcp.McpToolProvider;
import fr.claudegateway.mcp.McpToolSupport;
import fr.claudegateway.runner.command.HostCommand;
import fr.claudegateway.runner.command.HostCommandException;
import fr.claudegateway.runner.command.HostCommandOrigin;
import fr.claudegateway.runner.command.HostCommandService;
import fr.claudegateway.runner.host.RunnerHostNotFoundException;

/**
 * Outil MCP {@code poste_executer} (F-284 / SF-284-03) : dépose une commande dans la <b>file du poste</b>
 * ({@link HostCommandService}), qui l'exécute par le runner <b>sans tour d'agent</b>, puis attend son issue
 * au plus {@code attendre_s}. Couche mince : l'autorisation (règles du projet, approbation humaine), le
 * journal et les bornes sont ceux de la file. Périmètre {@code postes:executer}, droit Forge, accès poste par
 * poste. Une IA n'approuve jamais : si le poste l'exige, l'outil rend « en attente d'approbation ».
 */
@Component
public class PosteExecuterTool implements McpToolProvider {

    static final String NAME = "poste_executer";

    private final HostCommandService commands;
    private final McpTerminalAccess terminalAccess;
    private final McpHostAccess hostAccess;
    private final McpResourceProperties resourceProperties;
    private final McpToolSupport support;

    public PosteExecuterTool(HostCommandService commands, McpTerminalAccess terminalAccess, McpHostAccess hostAccess,
            McpResourceProperties resourceProperties, McpToolSupport support) {
        this.commands = commands;
        this.terminalAccess = terminalAccess;
        this.hostAccess = hostAccess;
        this.resourceProperties = resourceProperties;
        this.support = support;
    }

    @Override
    public SyncToolSpecification specification() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("host_id", McpToolSupport.property("string", "Identifiant (UUID) du poste."));
        properties.put("command", McpToolSupport.property("string",
                "La commande, exécutée telle quelle (8 192 caractères au plus). Un script PowerShell entier "
                        + "peut être passé comme commande avec shell=powershell."));
        properties.put("shell", McpToolSupport.property("string",
                "Facultatif : posix, powershell ou cmd. Absent = l'interpréteur du poste."));
        properties.put("project_id", McpToolSupport.property("string",
                "Facultatif : projet du poste (dossier de départ et règles d'autorisation). Absent = le "
                        + "terminal du poste, à sa racine."));
        properties.put("timeout_s", McpToolSupport.property("integer",
                "Facultatif : délai d'exécution en secondes (1 à 600, défaut 120)."));
        properties.put("attendre_s", McpToolSupport.property("integer",
                "Facultatif : attendre la fin au plus tant de secondes (0 à 50, défaut 30)."));
        Tool tool = Tool.builder()
                .name(NAME)
                .title("Exécuter une commande sur un poste")
                .description("Dépose une commande dans la file du poste ; le runner l'exécute sans tour "
                        + "d'agent (aucun coût de modèle) et la sortie exacte revient, avec le code de sortie. "
                        + "Mêmes règles d'autorisation que l'Atelier : si le poste exige une approbation, la "
                        + "commande attend qu'un humain l'approuve dans l'application (une IA ne l'accorde "
                        + "jamais). Si elle n'a pas fini, relire avec poste_execution_suivre.")
                .inputSchema(McpToolSupport.objectSchema(properties, List.of("host_id", "command")))
                .annotations(new ToolAnnotations("Exécuter une commande sur un poste",
                        Boolean.FALSE, Boolean.TRUE, Boolean.FALSE, Boolean.TRUE, Boolean.FALSE))
                .build();

        return SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> {
                    McpCallContext ctx = McpCallContext.require(exchange);
                    if (!ctx.hasScope(McpScopes.POSTES_EXECUTER)) {
                        return support.deniedScope(McpScopes.POSTES_EXECUTER);
                    }
                    if (!terminalAccess.hasForgeAccess(ctx.user())) {
                        return support.error("Accès refusé : ce compte n'a pas le droit Forge requis.");
                    }
                    Map<String, Object> args = request.arguments();
                    UUID hostId = McpToolSupport.parseUuid(args.get("host_id"));
                    if (hostId == null) {
                        return support.error("host_id manquant ou invalide (UUID attendu).");
                    }
                    if (!hostAccess.canAccess(ctx, hostId)) {
                        return support.deniedHost();
                    }
                    Object rawProject = args.get("project_id");
                    UUID projectId = McpToolSupport.parseUuid(rawProject);
                    if (rawProject != null && McpToolSupport.parseString(rawProject) != null && projectId == null) {
                        return support.error("project_id invalide (UUID attendu).");
                    }
                    Long timeoutMs = seconds(args.get("timeout_s"));
                    HostCommand created;
                    try {
                        created = commands.submit(new HostCommandService.Submission(ctx.user().id(), hostId,
                                projectId, McpToolSupport.parseString(args.get("command")),
                                McpToolSupport.parseString(args.get("shell")), timeoutMs, null,
                                HostCommandOrigin.MCP, ctx.clientLabel()));
                    } catch (HostCommandException ex) {
                        return support.error(ex.getMessage());
                    } catch (RunnerHostNotFoundException ex) {
                        return support.deniedHost();
                    }
                    int wait = PosteCommandeToolSupport.waitSeconds(args.get("attendre_s"));
                    HostCommand current = commands.await(ctx.user().id(), created.getId(), wait * 1000L)
                            .orElse(created);
                    return PosteCommandeToolSupport.render(current, support, resourceProperties);
                })
                .build();
    }

    private static Long seconds(Object raw) {
        if (raw == null) {
            return null;
        }
        try {
            return Math.round(Double.parseDouble(raw.toString().trim()) * 1000d);
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
