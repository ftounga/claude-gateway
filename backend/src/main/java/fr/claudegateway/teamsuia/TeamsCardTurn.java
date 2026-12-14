package fr.claudegateway.teamsuia;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import org.springframework.stereotype.Component;

import fr.claudegateway.atelier.AtelierChatService;
import fr.claudegateway.atelier.AtelierChatService.AtelierChatResult;
import fr.claudegateway.atelier.AtelierMcpTurnLauncher;
import fr.claudegateway.atelier.live.LiveTurn;
import fr.claudegateway.atelier.live.LiveTurnRegistry;

/**
 * F-300 / SF-300-04 — <b>un tour sans écran</b> dans le terminal d'un sujet, avec le message d'une carte Teams : le
 * même mécanisme que les passages par sujet (F-296 / SF-296-05) et les routines (F-183) — tour vivant, même modèle,
 * mêmes outils, mêmes validations. Un sujet occupé n'est jamais interrompu.
 */
@Component
public class TeamsCardTurn {

    /** L'issue d'un tour : {@code reason} nul = complet. */
    public record Outcome(boolean started, String reason, String reply, BigDecimal costUsd) {

        static Outcome busy() {
            return new Outcome(false, "sujet occupé, un tour y tourne déjà", null, BigDecimal.ZERO);
        }
    }

    private final AtelierChatService chatService;
    private final LiveTurnRegistry liveTurns;
    private final AtelierMcpTurnLauncher headless;

    public TeamsCardTurn(AtelierChatService chatService, LiveTurnRegistry liveTurns, AtelierMcpTurnLauncher headless) {
        this.chatService = chatService;
        this.liveTurns = liveTurns;
        this.headless = headless;
    }

    /**
     * Lance le tour et l'attend.
     *
     * @param capUsd plafond de ce tour (part du plafond du traitement), {@code null} : aucun
     */
    public Outcome run(UUID userId, UUID workspaceId, String message, BigDecimal capUsd) {
        java.util.Optional<LiveTurn> opened = liveTurns.openIfIdle(userId, workspaceId, message);
        if (opened.isEmpty()) {
            return Outcome.busy();
        }
        LiveTurn turn = opened.get();
        AtomicBoolean machineLost = new AtomicBoolean(false);
        chatService.muteOutcomePush(userId, workspaceId);
        try {
            turn.publish("started", Map.of("turnId", turn.turnId().toString(), "startedAt", turn.startedAtMs()));
            if (capUsd != null) {
                chatService.capSpend(userId, workspaceId, capUsd);
            }
            AtelierChatResult result = chatService.chatStreaming(userId, workspaceId, message,
                    headless.headlessListener(turn, () -> machineLost.set(true)));
            Map<String, Object> done = new java.util.LinkedHashMap<>();
            done.put("reply", result.reply());
            done.put("messageId", result.messageId() == null ? null : result.messageId().toString());
            done.put("budgetReached", result.budgetReached());
            done.put("followUp", false);
            turn.publish("done", done);
            String reason = result.interrupted() ? "interrompu"
                    : result.budgetReached() ? "plafond atteint"
                    : machineLost.get() || result.stoppedByMachine() ? "poste perdu en cours de traitement"
                    : null;
            return new Outcome(true, reason, result.reply(),
                    result.costUsd() == null ? BigDecimal.ZERO : result.costUsd());
        } catch (RuntimeException ex) {
            turn.publish("error", Map.of("error", "teams_routing_failed"));
            return new Outcome(false, "échec du tour (" + ex.getClass().getSimpleName() + ")", null, BigDecimal.ZERO);
        } finally {
            chatService.releaseSpendCap(userId, workspaceId);
            chatService.unmuteOutcomePush(userId, workspaceId);
            liveTurns.close(turn);
        }
    }
}
