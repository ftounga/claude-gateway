// MESURE SF-288-06 — PR jetable, NE PAS MERGER.
package fr.claudegateway.jarvis;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;

import fr.claudegateway.agent.AgentTool;
import fr.claudegateway.atelier.AtelierMessage;
import fr.claudegateway.atelier.JarvisAtelierPort;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.jarvis.budget.JarvisBudgetService;
import fr.claudegateway.jarvis.calendar.JarvisCalendarActionService;
import fr.claudegateway.jarvis.calendar.JarvisCalendarToolCatalog;
import fr.claudegateway.jarvis.fastbrain.JarvisDelegationRegistry;
import fr.claudegateway.jarvis.fastbrain.JarvisFastContextBuilder;
import fr.claudegateway.jarvis.fastbrain.JarvisWorkPhase;
import fr.claudegateway.jarvis.fastbrain.JarvisWorks;
import fr.claudegateway.jarvis.mail.JarvisMailActionService;
import fr.claudegateway.jarvis.mail.JarvisMailToolCatalog;
import fr.claudegateway.jarvis.notices.JarvisNoticeService;
import fr.claudegateway.jarvis.portrait.JarvisPortraitNote;
import fr.claudegateway.jarvis.portrait.JarvisPortraitService;
import fr.claudegateway.jarvis.preferences.JarvisPreferenceService;
import fr.claudegateway.jarvis.preferences.JarvisSobriety;
import fr.claudegateway.jarvis.state.JarvisStateNote;
import fr.claudegateway.jarvis.state.extract.StateExtractEnqueuer;
import fr.claudegateway.jarvis.thread.JarvisLinkService;

/**
 * F-288 / SF-288-03 — Jarvis côté terminal : l'implémentation du {@link JarvisAtelierPort}.
 *
 * <p>Chaque méthode reprend <b>telle quelle</b> la logique qui vivait dans {@code AtelierChatService} (mêmes gardes
 * « composant absent ⇒ rien », même ordre, mêmes textes). Chaque composant reste facultatif, branché par mutateur
 * comme avant ; l'univers reste lu à la demande ({@link ObjectProvider}) pour ne créer aucune dépendance de
 * construction.</p>
 */
@Component
public class JarvisAtelierAdapter implements JarvisAtelierPort {

    private static final Logger log = LoggerFactory.getLogger(JarvisAtelierAdapter.class);

    private JarvisDelegationRegistry jarvisDelegations;
    private JarvisLinkService jarvisLinks;
    private JarvisStateNote jarvisStateNote;
    private StateExtractEnqueuer stateExtract;
    private JarvisNoticeService jarvisNotices;
    private JarvisUsageService jarvisUsage;
    private JarvisBudgetService jarvisBudget;
    private ObjectProvider<JarvisFastContextBuilder> jarvisContext;
    private JarvisPortraitService jarvisPortraits;
    private JarvisPreferenceService jarvisPreferences;
    private JarvisSobriety jarvisSobriety;
    private JarvisMailActionService jarvisMailActions;
    private JarvisCalendarToolCatalog jarvisCalendarTools;
    private JarvisCalendarActionService jarvisCalendarActions;
    private JarvisMailToolCatalog jarvisMailTools;

    /** F-235 / SF-235-04 (D10) — les délégations du cerveau rapide : la demande reformulée qui attend un fil. */
    @Autowired(required = false)
    public void setJarvisDelegations(JarvisDelegationRegistry jarvisDelegations) {
        this.jarvisDelegations = jarvisDelegations;
    }

    /** F-245 / SF-245-03 — la ligne-lien du fil Jarvis, terminée à la fin d'un tour délégué. */
    @Autowired(required = false)
    public void setJarvisLinks(JarvisLinkService jarvisLinks) {
        this.jarvisLinks = jarvisLinks;
    }

    /** F-247 / SF-247-11 — l'état connu joint au message d'un tour Jarvis, poste éteint. */
    @Autowired(required = false)
    public void setJarvisStateNote(JarvisStateNote jarvisStateNote) {
        this.jarvisStateNote = jarvisStateNote;
    }

    /** F-247 / SF-247-04 — l'extraction d'état après le tour. */
    @Autowired(required = false)
    public void setStateExtract(StateExtractEnqueuer stateExtract) {
        this.stateExtract = stateExtract;
    }

    /** F-272 / SF-272-05 — les annonces de fin de délégation. */
    @Autowired(required = false)
    public void setJarvisNotices(JarvisNoticeService jarvisNotices) {
        this.jarvisNotices = jarvisNotices;
    }

    /** F-239 / SF-239-12 — le compteur de Jarvis. */
    @Autowired(required = false)
    public void setJarvisUsage(JarvisUsageService jarvisUsage) {
        this.jarvisUsage = jarvisUsage;
    }

    /** F-244 / SF-244-03 — la porte du budget de Jarvis. */
    @Autowired(required = false)
    public void setJarvisBudget(JarvisBudgetService jarvisBudget) {
        this.jarvisBudget = jarvisBudget;
    }

    /** F-245 / SF-245-02 (D7) — l'univers de Jarvis, lu à la demande (aucune dépendance de construction). */
    @Autowired(required = false)
    public void setJarvisContext(ObjectProvider<JarvisFastContextBuilder> jarvisContext) {
        this.jarvisContext = jarvisContext;
    }

    /** F-241 / SF-241-03 — le portrait. */
    @Autowired(required = false)
    public void setJarvisPortraits(JarvisPortraitService jarvisPortraits) {
        this.jarvisPortraits = jarvisPortraits;
    }

    /** F-235 / SF-235-09 (D18) — la personnalité de Jarvis (réglage d'humour) et le ton sobre forcé. */
    @Autowired(required = false)
    public void setJarvisPersonality(JarvisPreferenceService jarvisPreferences, JarvisSobriety jarvisSobriety) {
        this.jarvisPreferences = jarvisPreferences;
        this.jarvisSobriety = jarvisSobriety;
    }

    /** F-242 / SF-242-06 — le « oui » vérifié des actions de courrier (fil Jarvis). */
    @Autowired(required = false)
    public void setJarvisMailActions(JarvisMailActionService jarvisMailActions) {
        this.jarvisMailActions = jarvisMailActions;
    }

    /** F-243 / SF-243-03 — l'outil d'agenda d'Opus, offert dans le seul fil Jarvis. */
    @Autowired(required = false)
    public void setJarvisCalendarTools(JarvisCalendarToolCatalog jarvisCalendarTools) {
        this.jarvisCalendarTools = jarvisCalendarTools;
    }

    /** F-243 / SF-243-03 — le « oui » vérifié côté serveur des poses d'agenda. */
    @Autowired(required = false)
    public void setJarvisCalendarActions(JarvisCalendarActionService jarvisCalendarActions) {
        this.jarvisCalendarActions = jarvisCalendarActions;
    }

    /** F-242 / SF-242-05 — les outils de courrier d'Opus, offerts dans le seul fil Jarvis. */
    @Autowired(required = false)
    public void setJarvisMailTools(JarvisMailToolCatalog jarvisMailTools) {
        this.jarvisMailTools = jarvisMailTools;
    }

    // ------------------------------------------------------------------------------------------ avant l'appel

    @Override
    public void gateDelegation(UUID userId, boolean hosted) {
        if (jarvisBudget != null) {
            jarvisBudget.gateDelegation(userId, hosted);
        }
    }

    @Override
    public String withVoiceTurnNotes(UUID userId, Workspace workspace, String consigne, String userText,
            String heardBeforeCut, boolean presentation) {
        // F-235 / SF-235-09 (D18) : la personnalité (variante figée selon le réglage d'humour) et, sur alerte,
        // incident ou erreur, la note « ton sobre » — toujours DANS LE MESSAGE, consigne système intouchée.
        if (jarvisPreferences != null) {
            boolean sober = jarvisSobriety != null && jarvisSobriety.sober(userId, userText);
            consigne = JarvisOralNote.appendTo(consigne, jarvisPreferences.humour(userId), sober);
        } else {
            consigne = JarvisOralNote.appendTo(consigne);
        }
        // F-233 / SF-233-09 (D10) — la réponse orale précédente a été coupée : seule la part entendue est signalée.
        consigne = JarvisOralNote.appendCut(consigne, heardBeforeCut);
        // F-241 / SF-241-03 (D6, D17) — le portrait, ENTIER, joint au message APRÈS la consigne orale.
        consigne = withPortrait(userId, consigne, presentation);
        // F-247 / SF-247-11 — poste du sujet hors ligne : l'état connu est joint AU MESSAGE.
        if (jarvisStateNote != null) {
            consigne = jarvisStateNote.appendTo(userId, workspace, consigne, presentation);
        }
        return consigne;
    }

    @Override
    public String withPortrait(UUID userId, String consigne, boolean presentation) {
        if (presentation) {
            return consigne + "\n\n" + JarvisPortraitNote.PRESENTATION_NOTE;
        }
        if (jarvisPortraits == null) {
            return consigne;
        }
        try {
            return jarvisPortraits.snapshot(userId)
                    .map(s -> JarvisPortraitNote.appendForOpus(consigne, s))
                    .orElse(consigne);
        } catch (RuntimeException e) {
            log.debug("Portrait non joint (best-effort) : {}", e.getClass().getSimpleName());
            return consigne;
        }
    }

    @Override
    public Delegation takeReformulation(UUID userId, UUID workspaceId, Integer chantier) {
        if (jarvisDelegations == null) {
            return null;
        }
        return toDelegation(jarvisDelegations.take(userId, workspaceId, chantier));
    }

    @Override
    public Delegation takeDirect(UUID userId, UUID workspaceId, Integer chantier) {
        if (jarvisDelegations == null) {
            return null;
        }
        return toDelegation(jarvisDelegations.takeDirect(userId, workspaceId, chantier));
    }

    private static Delegation toDelegation(JarvisDelegationRegistry.Reformulation r) {
        return r == null ? null : new Delegation(r.delegationId(), r.demande(), r.label(), r.linkId());
    }

    @Override
    public String universe(UUID userId) {
        if (jarvisContext == null) {
            return "";
        }
        JarvisFastContextBuilder builder = jarvisContext.getIfAvailable();
        return builder == null ? "" : builder.reference(userId);
    }

    @Override
    public String withMailNote(UUID userId, Workspace workspace, String consigne) {
        return jarvisMailTools == null ? consigne : jarvisMailTools.withNote(userId, workspace, consigne);
    }

    @Override
    public String onUserMessageMail(UUID userId, UUID workspaceId, UUID messageId, String text, boolean phoneLocked) {
        return jarvisMailActions == null ? null
                : jarvisMailActions.onUserMessage(userId, workspaceId, messageId, text, phoneLocked);
    }

    @Override
    public String onUserMessageCalendar(UUID userId, UUID workspaceId, UUID messageId, String text,
            boolean phoneLocked) {
        return jarvisCalendarActions == null ? null
                : jarvisCalendarActions.onUserMessage(userId, workspaceId, messageId, text, phoneLocked);
    }

    @Override
    public List<AgentTool> tools(UUID userId, Workspace workspace) {
        List<AgentTool> tools = new ArrayList<>();
        // F-242 / SF-242-05 (D11) : le courrier du PO, dans le SEUL fil Jarvis et avec une boîte reliée.
        if (jarvisMailTools != null) {
            tools.addAll(jarvisMailTools.toolsFor(userId, workspace));
        }
        // F-243 / SF-243-03 (D5) : poser un rendez-vous dans l'agenda pro, dans le SEUL fil Jarvis.
        if (jarvisCalendarTools != null) {
            tools.addAll(jarvisCalendarTools.toolsFor(userId, workspace));
        }
        return tools;
    }

    // ------------------------------------------------------------------------------------------ pendant le tour

    @Override
    public boolean isCalendarTool(String name) {
        return JarvisCalendarToolCatalog.isCalendarTool(name);
    }

    @Override
    public boolean isMailTool(String name) {
        return JarvisMailToolCatalog.isMailTool(name);
    }

    @Override
    public ToolResult executeCalendarTool(UUID userId, Workspace workspace, String name, JsonNode input) {
        if (jarvisCalendarTools == null) {
            return new ToolResult("L'agenda n'est pas disponible : réponds sans lui.", true);
        }
        JarvisCalendarToolCatalog.Result result = jarvisCalendarTools.execute(userId, workspace, name, input);
        return new ToolResult(result.content(), result.error());
    }

    @Override
    public ToolResult executeMailTool(UUID userId, Workspace workspace, String name, JsonNode input) {
        if (jarvisMailTools == null) {
            return new ToolResult("Le courrier n'est pas disponible : réponds sans lui.", true);
        }
        JarvisMailToolCatalog.Result result = jarvisMailTools.execute(userId, workspace, name, input);
        return new ToolResult(result.content(), result.error());
    }

    @Override
    public void delegationExecuting(UUID userId, UUID delegationId) {
        if (jarvisDelegations != null) {
            jarvisDelegations.phase(userId, delegationId, JarvisWorkPhase.EXECUTING);
        }
    }

    // ------------------------------------------------------------------------------------------ après le tour

    @Override
    public void delegationFinished(UUID userId, UUID delegationId, boolean interrupted, String reply) {
        if (jarvisDelegations != null) {
            jarvisDelegations.finished(userId, delegationId, interrupted
                    ? JarvisWorkPhase.CANCELLED
                    : JarvisWorks.asksConfirmation(reply) ? JarvisWorkPhase.WAITING_YES : JarvisWorkPhase.DONE);
        }
    }

    @Override
    public void delegationFailed(UUID userId, UUID delegationId) {
        if (jarvisDelegations != null) {
            jarvisDelegations.finished(userId, delegationId, JarvisWorkPhase.FAILED);
        }
    }

    @Override
    public void finishLink(UUID userId, UUID linkId, AtelierMessage reply, boolean interrupted) {
        if (jarvisLinks != null) {
            jarvisLinks.finish(userId, linkId, reply, interrupted);
        }
    }

    @Override
    public void announceDelegation(UUID userId, UUID delegationId, Workspace workspace, String label,
            AtelierMessage reply, boolean failed) {
        if (jarvisNotices == null || delegationId == null) {
            return;
        }
        try {
            jarvisNotices.delegationDone(userId, delegationId, workspace.isJarvisThread() ? null : workspace.getId(),
                    label, workspace.isJarvisThread() ? null : workspace.getName(),
                    reply == null ? null : JarvisReplies.oralLine(reply.getContent()), failed);
        } catch (RuntimeException e) {
            log.debug("Annonce de délégation non posée ({})", e.getClass().getSimpleName());
        }
    }

    @Override
    public void addOpus(UUID userId, Supplier<BigDecimal> cost) {
        if (jarvisUsage != null) {
            jarvisUsage.addOpus(userId, cost.get());
        }
    }

    @Override
    public void afterTurn(UUID userId, UUID workspaceId, AtelierMessage assistant) {
        if (stateExtract != null) {
            stateExtract.afterTurn(userId, workspaceId, assistant.getId());
        }
    }

    @Override
    public String replayLink(String content) {
        return JarvisLinkService.replay(content);
    }
}
