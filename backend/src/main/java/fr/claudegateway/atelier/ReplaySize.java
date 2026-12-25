package fr.claudegateway.atelier;

import java.util.List;

import fr.claudegateway.agent.AgentContentBlock;
import fr.claudegateway.agent.AgentImageFitter;
import fr.claudegateway.agent.AgentMessage;

/**
 * Taille en jetons d'une conversation <b>telle qu'elle part</b> au fournisseur (F-310 / SF-310-02) : rubans envoyés,
 * raisonnement signé et images compris, consigne système et outils exclus (~65 000 jetons mesurés). Une estimation,
 * sans appel réseau.
 */
final class ReplaySize {

    /**
     * Caractères par jeton, mesurés en production : médiane sur 47 paires de tours successifs sans nettoyage (24/11 au
     * 25/12/2026), croissance du contexte facturé contre caractères du ruban.
     */
    static final double CHARS_PER_TOKEN = 2.45;
    /** Un document : ordre de grandeur, ses pages étant converties par le fournisseur. */
    private static final int BASE64_CHARS_PER_DOCUMENT_TOKEN = 40;
    private static final long MIN_DOCUMENT_TOKENS = 3_000L;

    private ReplaySize() {
    }

    static long tokensOf(List<AgentMessage> messages) {
        long tokens = 0L;
        for (AgentMessage message : messages) {
            for (AgentContentBlock block : message.content()) {
                tokens += tokensOf(block);
            }
        }
        return tokens;
    }

    private static long tokensOf(AgentContentBlock block) {
        return switch (block) {
            case AgentContentBlock.Text text -> ofText(text.text());
            case AgentContentBlock.ToolUse use -> ofText(use.name()) + ofText(String.valueOf(use.input()));
            case AgentContentBlock.ToolResult result -> result.blocks() == null || result.blocks().isEmpty()
                    ? ofText(result.content())
                    : result.blocks().stream().mapToLong(ReplaySize::tokensOf).sum();
            case AgentContentBlock.Reasoning reasoning -> ofText(reasoning.text()) + ofText(reasoning.signature());
            case AgentContentBlock.RedactedReasoning redacted -> ofText(redacted.data());
            case AgentContentBlock.ServerTool server -> ofText(String.valueOf(server.raw()));
            case AgentContentBlock.Image image -> AgentImageFitter.visualTokens(image);
            case AgentContentBlock.Document document -> Math.max(MIN_DOCUMENT_TOKENS,
                    (document.base64Data() == null ? 0 : document.base64Data().length())
                            / BASE64_CHARS_PER_DOCUMENT_TOKEN);
        };
    }

    private static long ofText(String text) {
        return text == null ? 0L : (long) Math.ceil(text.length() / CHARS_PER_TOKEN);
    }
}
