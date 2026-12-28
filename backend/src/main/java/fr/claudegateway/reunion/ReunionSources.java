package fr.claudegateway.reunion;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Component;

import fr.claudegateway.atelier.promptsource.PromptSourceFileRepository;
import fr.claudegateway.reunion.ReunionDtos.BriefView;
import fr.claudegateway.reunion.ReunionDtos.SubjectView;
import fr.claudegateway.reunion.ReunionExceptions.InvalidReunionRequestException;

/**
 * <b>D'où peut venir une réponse en réunion</b> (F-306 / SF-306-02, cadrage D7-D8) : la dernière fiche de chaque sujet
 * demandé ; à défaut, son {@code STATE.md} tel que la passerelle l'a lu en dernier ; à défaut, rien — et on le dit.
 *
 * <p><b>Isolation.</b> Un sujet d'un autre compte ⇒ 404 avant toute lecture ; chaque lecture filtre {@code user_id}.</p>
 */
@Component
public class ReunionSources {

    /** Sujets au plus dans une question : au-delà, la réponse n'est plus celle d'une réunion. */
    static final int MAX_SUBJECTS = 12;
    /** Part de STATE.md transmise ; au-delà, coupée, et la coupe se dit. */
    static final int MAX_STATE_CHARS = 24_000;
    private static final String STATE_FILE = "STATE.md";

    /** La nature d'une source. */
    public enum Kind { FICHE, STATE, AUCUNE }

    /** Une source : {@code content} et {@code at} absents pour {@link Kind#AUCUNE}. */
    record Source(UUID workspaceId, String subjectName, Kind kind, OffsetDateTime at, boolean ofToday, boolean cut,
            String content) {
    }

    private final MeetingBriefService briefs;
    private final PromptSourceFileRepository files;
    private final Clock clock;

    public ReunionSources(MeetingBriefService briefs, PromptSourceFileRepository files, Clock clock) {
        this.briefs = briefs;
        this.files = files;
        this.clock = clock;
    }

    /** Les sources des sujets donnés ; aucun sujet donné ⇒ ceux qui ont une fiche, la plus récente d'abord. */
    List<Source> of(UUID userId, Collection<UUID> workspaceIds) {
        List<BriefView> latest = briefs.briefs(userId);
        if (workspaceIds == null || workspaceIds.isEmpty()) {
            return latest.stream().limit(MAX_SUBJECTS).map(ReunionSources::fromBrief).toList();
        }
        List<SubjectView> subjects = briefs.requireSubjects(userId, workspaceIds);
        if (subjects.size() > MAX_SUBJECTS) {
            throw new InvalidReunionRequestException("Au plus " + MAX_SUBJECTS + " sujets par question.");
        }
        List<Source> out = new ArrayList<>();
        for (SubjectView subject : subjects) {
            out.add(latest.stream().filter(brief -> brief.workspaceId().equals(subject.workspaceId())).findFirst()
                    .map(ReunionSources::fromBrief).orElseGet(() -> fromState(userId, subject)));
        }
        return out;
    }

    private static Source fromBrief(BriefView brief) {
        return new Source(brief.workspaceId(), brief.subjectName(), Kind.FICHE, brief.producedAt(), brief.ofToday(),
                brief.content().endsWith(MeetingBriefs.CUT_NOTE), brief.content());
    }

    private Source fromState(UUID userId, SubjectView subject) {
        return files.findByUserIdAndWorkspaceIdAndPath(userId, subject.workspaceId(), STATE_FILE)
                .filter(file -> file.getContent() != null && !file.getContent().isBlank())
                .map(file -> {
                    String content = file.getContent().strip();
                    boolean cut = content.length() > MAX_STATE_CHARS;
                    return new Source(subject.workspaceId(), subject.name(), Kind.STATE, file.getObservedAt(),
                            ReunionDay.isToday(file.getObservedAt(), clock), cut,
                            cut ? content.substring(0, MAX_STATE_CHARS) + "\n[STATE.md coupé ici]" : content);
                })
                .orElseGet(() -> new Source(subject.workspaceId(), subject.name(), Kind.AUCUNE, null, false, false,
                        null));
    }
}
