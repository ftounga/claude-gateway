package fr.claudegateway.atelier;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import com.fasterxml.jackson.databind.JsonNode;

import fr.claudegateway.agent.AgentTool;

/**
 * F-288 / SF-288-03 — <b>ce que le terminal demande à Jarvis</b> pendant un tour, sans connaître Jarvis.
 *
 * <p>{@link AtelierChatService} parlait directement à quatorze composants de Jarvis (budget, délégations, ligne-lien,
 * notes du message, courrier, agenda, compteur, extraction d'état…). Il ne parle plus qu'à ce port, que le module Jarvis
 * implémente ({@code JarvisAtelierAdapter}) ; chaque méthode y fait <b>exactement</b> ce que faisait le service, dans
 * le même ordre, avec les mêmes gardes « composant absent ⇒ rien ». Port absent (noyau seul) : aucun comportement de
 * Jarvis. La preuve que le payload envoyé au fournisseur n'a pas changé d'un octet :
 * {@code JarvisAtelierPayloadGoldenTest}.</p>
 *
 * <p>Toutes les méthodes sont best-effort sauf {@link #gateDelegation}, qui peut lever un
 * {@link NamedTurnRefusalException} AVANT tout appel au fournisseur.</p>
 */
public interface JarvisAtelierPort {

    /** Une délégation du cerveau rapide prise par ce tour ({@code request} vide pour un tour direct). */
    record Delegation(UUID delegationId, String request, String label, UUID linkId) {
    }

    /** L'issue d'un outil de Jarvis (courrier, agenda). */
    record ToolResult(String content, boolean error) {
    }

    // ------------------------------------------------------------------------------------------ avant l'appel

    /** La porte du budget de Jarvis, AVANT tout appel (F-244 / SF-244-03) ; peut lever un refus nommé. */
    void gateDelegation(UUID userId, boolean hosted);

    /**
     * Les notes d'un tour né à la voix, DANS LE MESSAGE et dans cet ordre : consigne orale (personnalité, ton sobre),
     * part entendue avant coupure, portrait (ou note de présentation), état connu du poste hors ligne.
     */
    String withVoiceTurnNotes(UUID userId, Workspace workspace, String consigne, String userText,
            String heardBeforeCut, boolean presentation);

    /** Le portrait joint au message d'un tour vocal, ou la note de présentation (F-241 / SF-241-03). */
    String withPortrait(UUID userId, String consigne, boolean presentation);

    /** La demande reformulée qui attend ce fil (F-235 / SF-235-04), ou {@code null}. */
    Delegation takeReformulation(UUID userId, UUID workspaceId, Integer chantier);

    /** Le tour direct né à la voix annoncé par l'écran (F-270 / SF-270-01), ou {@code null}. */
    Delegation takeDirect(UUID userId, UUID workspaceId, Integer chantier);

    /** L'univers du fil Jarvis (F-245 / SF-245-02) ; vide s'il n'y en a pas. */
    String universe(UUID userId);

    /** La note du courrier jointe au message du fil Jarvis (F-242 / SF-242-05) ; sinon {@code consigne} inchangée. */
    String withMailNote(UUID userId, Workspace workspace, String consigne);

    /** Le « oui » vérifié d'une action de courrier en attente (F-242 / SF-242-06) : la note à joindre, ou {@code null}. */
    String onUserMessageMail(UUID userId, UUID workspaceId, UUID messageId, String text, boolean phoneLocked);

    /** Le « oui » vérifié d'une pose d'agenda en attente (F-243 / SF-243-03) : la note à joindre, ou {@code null}. */
    String onUserMessageCalendar(UUID userId, UUID workspaceId, UUID messageId, String text, boolean phoneLocked);

    /** Les outils de courrier puis d'agenda offerts à ce terminal (fil Jarvis seulement). */
    List<AgentTool> tools(UUID userId, Workspace workspace);

    // ------------------------------------------------------------------------------------------ pendant le tour

    boolean isCalendarTool(String name);

    boolean isMailTool(String name);

    ToolResult executeCalendarTool(UUID userId, Workspace workspace, String name, JsonNode input);

    ToolResult executeMailTool(UUID userId, Workspace workspace, String name, JsonNode input);

    /** Le travail délégué agit sur le poste : phase « exécute » (F-270 / SF-270-01). */
    void delegationExecuting(UUID userId, UUID delegationId);

    // ------------------------------------------------------------------------------------------ après le tour

    /** L'issue du travail délégué : interrompu, en attente d'un « oui », ou fait (F-270 / SF-270-01). */
    void delegationFinished(UUID userId, UUID delegationId, boolean interrupted, String reply);

    /** Le travail délégué a échoué (tour coupé). */
    void delegationFailed(UUID userId, UUID delegationId);

    /** La ligne-lien du fil Jarvis passe à « fait », « interrompu » ou « échec » (F-245 / SF-245-03). */
    void finishLink(UUID userId, UUID linkId, AtelierMessage reply, boolean interrupted);

    /** La fin d'un tour délégué devient une annonce (F-272 / SF-272-05). */
    void announceDelegation(UUID userId, UUID delegationId, Workspace workspace, String label, AtelierMessage reply,
            boolean failed);

    /** Le coût d'un tour Opus né de Jarvis, compté à la journée de Jarvis ; {@code cost} n'est lu que s'il compte. */
    void addOpus(UUID userId, Supplier<BigDecimal> cost);

    /** Les sorties d'outils du tour partent à l'extraction d'état (F-247 / SF-247-04). */
    void afterTurn(UUID userId, UUID workspaceId, AtelierMessage assistant);

    /** Une ligne-lien du fil Jarvis rejouée en texte court (F-245 / SF-245-03, D6). */
    String replayLink(String content);
}
