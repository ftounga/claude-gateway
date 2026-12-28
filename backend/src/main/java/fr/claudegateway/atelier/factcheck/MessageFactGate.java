package fr.claudegateway.atelier.factcheck;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import fr.claudegateway.atelier.AtelierMessage;
import fr.claudegateway.atelier.AtelierMessageRepository;
import fr.claudegateway.atelier.AtelierToolTrace;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.sends.MessageBlocks;

/**
 * <b>La porte des faits avant un message à partir</b> (F-304 / SF-304-01).
 *
 * <p>Rassemble les sources de la fenêtre (une heure par défaut : compromis PO « un fait vivant de plus d'une heure
 * est relu ») — résultats d'outils du tour, résultats d'outils des réponses récentes du terminal, paroles de
 * l'utilisateur — puis laisse {@link MessageFacts} juger, littéralement. Ne lève jamais : une panne de lecture
 * réduit les sources au tour en cours.</p>
 *
 * <p><b>Isolation</b> : le terminal est celui du tour (déjà possédé) ; l'historique est relu par
 * {@code (workspace_id, user_id)}, les échanges du poste par {@link HostExchanges}.</p>
 *
 * <p><b>Coupe-circuit</b> : {@code app.atelier.message-check.enabled=false} ⇒ {@link #isActiveFor} faux, la boucle
 * se comporte comme avant F-304.</p>
 */
@Service
public class MessageFactGate {

    private static final Logger log = LoggerFactory.getLogger(MessageFactGate.class);
    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    static final String USER_LABEL = "dit par vous";
    /**
     * Les outils dont le résultat n'est PAS une lecture de la source : {@code recall} rend d'anciens échanges (la parole
     * de l'agent elle-même), les autres renvoient ce que l'agent vient d'écrire.
     */
    private static final java.util.Set<String> NOT_READINGS = java.util.Set.of("recall", "set_plan", "write_file",
            "edit_file", "multi_edit");

    private final AtelierMessageRepository messages;
    private final HostExchanges exchanges;
    private final Clock clock;
    private final boolean enabled;
    private final int windowMinutes;
    private final boolean followUp;
    private final boolean secondFinding;
    private fr.claudegateway.teamsuia.TeamsUiaService teams;

    public MessageFactGate(AtelierMessageRepository messages, HostExchanges exchanges, Clock clock,
            @Value("${app.atelier.message-check.enabled:true}") boolean enabled,
            @Value("${app.atelier.message-check.window-minutes:60}") int windowMinutes,
            @Value("${app.atelier.message-check.follow-up:true}") boolean followUp,
            @Value("${app.atelier.message-check.second-finding:true}") boolean secondFinding) {
        this.messages = messages;
        this.exchanges = exchanges;
        this.clock = clock;
        this.enabled = enabled;
        this.windowMinutes = Math.max(5, Math.min(1440, windowMinutes));
        this.followUp = followUp;
        this.secondFinding = secondFinding;
    }

    /** Dit si Teams est lisible sur le poste (F-312 / SF-312-02) ; absent ⇒ jamais lisible. */
    @Autowired(required = false)
    void setTeams(fr.claudegateway.teamsuia.TeamsUiaService teams) {
        this.teams = teams;
    }

    /** Vrai si la porte s'applique à ce terminal (hors terminal Teams, coupe-circuit levé). */
    public boolean isActiveFor(Workspace workspace) {
        return enabled && workspace != null && !workspace.isTeamsTerminal();
    }

    /** Un appel d'outil du tour en cours : son nom, son résultat, s'il est en erreur, son entrée (JSON). */
    public record TurnCall(String name, String result, boolean error, String input) {
    }

    /**
     * Le verdict de la réponse.
     *
     * @param turnCalls     les appels d'outils du tour en cours
     * @param turnUserTexts la demande du tour et les précisions arrivées en route
     */
    public MessageFacts.Verdict check(UUID userId, Workspace workspace, String reply, List<TurnCall> turnCalls,
            List<String> turnUserTexts) {
        if (!isActiveFor(workspace) || reply == null || !reply.contains("```")) {
            return MessageFacts.Verdict.EMPTY;
        }
        List<MessageBlocks.Block> blocks = MessageBlocks.parse(reply);
        if (blocks.isEmpty()) {
            return MessageFacts.Verdict.EMPTY;
        }
        Instant now = clock.instant();
        List<MessageFacts.Source> sources = new ArrayList<>();
        List<String> commands = new ArrayList<>();
        for (String text : turnUserTexts == null ? List.<String>of() : turnUserTexts) {
            if (text != null && !text.isBlank()) {
                sources.add(new MessageFacts.Source(text, USER_LABEL, now));
            }
        }
        // Le tour en cours d'abord, du plus récent au plus ancien : la source citée est la lecture la plus fraîche.
        List<TurnCall> calls = turnCalls == null ? List.of() : turnCalls;
        for (int i = calls.size() - 1; i >= 0; i--) {
            TurnCall call = calls.get(i);
            if (isReading(call.name(), call.result(), call.error())) {
                sources.add(new MessageFacts.Source(call.result(), readLabel(call.name()), now));
                addCommand(commands, call.input());
            }
        }
        sources.addAll(historySources(userId, workspace, now, commands));
        int offset = PARIS.getRules().getOffset(now).getTotalSeconds() / 3600;
        HostExchanges.Exchanges known = exchanges == null ? HostExchanges.Exchanges.EMPTY
                : exchanges.of(userId, workspace, now);
        return MessageFacts.check(reply, sources, known.sent(), offset)
                .with(followUps(userId, workspace, blocks, sources, known, now), findings(blocks, commands));
    }

    /** Le constat sans seconde voie ni témoin de chaque bloc (F-312 / SF-312-03), par rang de bloc. */
    private Map<Integer, String> findings(List<MessageBlocks.Block> blocks, List<String> commands) {
        Map<Integer, String> out = new HashMap<>();
        if (secondFinding) {
            for (MessageBlocks.Block block : blocks) {
                String finding = Findings.unsupported(block.body(), commands);
                if (finding != null) {
                    out.put(block.index(), finding);
                }
            }
        }
        return out;
    }

    private static void addCommand(List<String> commands, String input) {
        if (input != null) {
            commands.add(input);
        }
    }

    /** Ce qui manque à chaque relance de la réponse (F-312 / SF-312-02), par rang de bloc. */
    private Map<Integer, FollowUps.FollowUp> followUps(UUID userId, Workspace workspace,
            List<MessageBlocks.Block> blocks, List<MessageFacts.Source> sources, HostExchanges.Exchanges known,
            Instant now) {
        if (!followUp || blocks.stream().noneMatch(b -> FollowUps.isFollowUp(b.body()))) {
            return Map.of();
        }
        List<TeamsExcerpts.Conversation> conversations = new ArrayList<>(known.conversations());
        for (MessageFacts.Source source : sources) { // lues par l'agent, ou collées dans la demande du tour
            conversations.addAll(TeamsExcerpts.parse(source.text(), source.at(), null));
        }
        boolean readable = teamsReadable(userId, workspace);
        Map<Integer, FollowUps.FollowUp> out = new HashMap<>();
        for (MessageBlocks.Block block : blocks) {
            FollowUps.FollowUp missing = FollowUps.check(block, conversations, sources, known.sent(),
                    now.minusSeconds(60L * windowMinutes), readable);
            if (missing != null) {
                out.put(block.index(), missing);
            }
        }
        return out;
    }

    /** Teams est lisible maintenant sur le poste du terminal. Sans appel au poste ; dans le doute, non. */
    private boolean teamsReadable(UUID userId, Workspace workspace) {
        if (teams == null || !workspace.isRunnerTarget() || workspace.getHostId() == null) {
            return false;
        }
        try {
            return teams.availability(userId, workspace.getHostId()).ready();
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /**
     * Résultats d'outils et paroles de l'utilisateur de la fenêtre, du plus récent au plus ancien. Jamais d'exception.
     *
     * @param commands reçoit l'entrée de chaque lecture (SF-312-03)
     */
    private List<MessageFacts.Source> historySources(UUID userId, Workspace workspace, Instant now,
            List<String> commands) {
        List<MessageFacts.Source> out = new ArrayList<>();
        try {
            OffsetDateTime since = OffsetDateTime.ofInstant(now.minusSeconds(60L * windowMinutes), PARIS);
            List<AtelierMessage> recent = messages
                    .findTop200ByWorkspaceIdAndUserIdAndCreatedAtGreaterThanEqualOrderByCreatedAtDesc(
                            workspace.getId(), userId, since);
            for (AtelierMessage message : recent) {
                Instant at = message.getCreatedAt() == null ? now : message.getCreatedAt().toInstant();
                if ("USER".equals(message.getRole())) {
                    if (message.getContent() != null && !message.getContent().isBlank()) {
                        out.add(new MessageFacts.Source(message.getContent(), USER_LABEL, at));
                    }
                } else if ("ASSISTANT".equals(message.getRole()) && message.getToolTrace() != null) {
                    List<AtelierToolTrace.Step> steps = AtelierToolTrace.fromJson(message.getToolTrace()).steps();
                    for (int s = steps.size() - 1; s >= 0; s--) {
                        List<AtelierToolTrace.Call> stepCalls = steps.get(s).calls() == null ? List.of()
                                : steps.get(s).calls();
                        for (int c = stepCalls.size() - 1; c >= 0; c--) {
                            AtelierToolTrace.Call call = stepCalls.get(c);
                            if (isReading(call.name(), call.result(), call.error())) {
                                out.add(new MessageFacts.Source(call.result(), readLabel(call.name()), at));
                                addCommand(commands, call.input() == null ? null : call.input().toString());
                            }
                        }
                    }
                }
            }
        } catch (RuntimeException ex) {
            log.debug("Contrôle des faits : historique non relu ({})", ex.getClass().getSimpleName());
        }
        return out;
    }

    private static boolean isReading(String tool, String result, boolean error) {
        return !error && result != null && !result.isBlank() && (tool == null || !NOT_READINGS.contains(tool));
    }

    static String readLabel(String toolName) {
        return "lu par " + (toolName == null || toolName.isBlank() ? "un outil" : toolName);
    }
}
