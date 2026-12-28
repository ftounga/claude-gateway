package fr.claudegateway.reunion;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.routine.RoutineService;

/**
 * <b>La fiche captée à la fin du tour</b> (F-306 / SF-306-01, cadrage D3) : le dernier bloc {@code ```fiche-reunion} de
 * la réponse d'un sujet sur poste est rangé. Peu importe l'origine du tour (routine « Fiche réunion », clavier).
 *
 * <p>Sans dépendance vers les routines ni le service de chat : il est injecté dans ce dernier sans former de cycle.
 * Best-effort : ne lève jamais, ne journalise aucun contenu.</p>
 */
@Component
public class MeetingBriefCapture {

    private static final Logger log = LoggerFactory.getLogger(MeetingBriefCapture.class);

    private final MeetingBriefRepository briefs;
    private final Clock clock;

    public MeetingBriefCapture(MeetingBriefRepository briefs, Clock clock) {
        this.briefs = briefs;
        this.clock = clock;
    }

    /**
     * Range la fiche de {@code reply} s'il y en a une.
     *
     * @return la fiche rangée, ou vide (pas de bloc, terminal qui n'est pas un sujet sur poste, échec)
     */
    public Optional<MeetingBrief> capture(UUID userId, Workspace workspace, UUID messageId, String reply) {
        try {
            if (userId == null || workspace == null || !RoutineService.isRoutineCapable(workspace)) {
                return Optional.empty();
            }
            Optional<String> content = MeetingBriefs.extract(reply);
            if (content.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(briefs.save(MeetingBrief.builder()
                    .userId(userId)
                    .workspaceId(workspace.getId())
                    .messageId(messageId)
                    .content(content.get())
                    .producedAt(OffsetDateTime.now(clock))
                    .build()));
        } catch (RuntimeException e) {
            log.warn("Fiche réunion non rangée (workspace={}, {})", workspace == null ? null : workspace.getId(),
                    e.getClass().getSimpleName());
            return Optional.empty();
        }
    }
}
