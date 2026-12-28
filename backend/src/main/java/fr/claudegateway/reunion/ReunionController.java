package fr.claudegateway.reunion;

import java.util.List;
import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import fr.claudegateway.atelier.AtelierAccessService;
import fr.claudegateway.auth.CurrentUser;
import fr.claudegateway.reunion.ReunionDtos.AnswerView;
import fr.claudegateway.reunion.ReunionDtos.AskRequest;
import fr.claudegateway.reunion.ReunionDtos.BriefView;
import fr.claudegateway.reunion.ReunionDtos.PrepareRequest;
import fr.claudegateway.reunion.ReunionDtos.PrepareResult;
import fr.claudegateway.reunion.ReunionDtos.ScheduleRequest;
import fr.claudegateway.reunion.ReunionDtos.SubjectView;

/**
 * <b>Le mode réunion</b> (F-306) : la fiche du matin (SF-306-01) et la réponse en réunion (SF-306-02). Aucun appel ne porte d'identifiant de compte : tout
 * part du principal. Droit d'Atelier exigé partout (rôle {@code ADMIN} compris d'office) : la fiche est un travail du
 * terminal.
 */
@RestController
@RequestMapping("/reunion")
public class ReunionController {

    private final MeetingBriefService briefs;
    private final ReunionAnswerService answers;
    private final AtelierAccessService atelierAccess;
    private final CurrentUser currentUser;

    public ReunionController(MeetingBriefService briefs, ReunionAnswerService answers,
            AtelierAccessService atelierAccess, CurrentUser currentUser) {
        this.briefs = briefs;
        this.answers = answers;
        this.atelierAccess = atelierAccess;
        this.currentUser = currentUser;
    }

    /** Les sujets possibles, leur routine de fiche et leur dernière fiche. */
    @GetMapping("/subjects")
    public List<SubjectView> subjects() {
        return briefs.subjects(caller());
    }

    /** La dernière fiche de chaque sujet. */
    @GetMapping("/briefs")
    public List<BriefView> latestBriefs() {
        return briefs.briefs(caller());
    }

    /** Programmer la fiche du matin sur les sujets cochés. */
    @PutMapping("/schedule")
    public List<SubjectView> schedule(@RequestBody ScheduleRequest request) {
        return briefs.schedule(caller(), request == null ? null : request.workspaceIds(),
                request == null ? null : request.runTime());
    }

    /** Préparer maintenant la fiche des sujets donnés. */
    @PostMapping("/briefs/prepare")
    public List<PrepareResult> prepare(@RequestBody PrepareRequest request) {
        return briefs.prepare(caller(), request == null ? null : request.workspaceIds());
    }

    /** Une question posée en réunion : une réponse écrite, courte, tirée des fiches (SF-306-02). */
    @PostMapping("/ask")
    public AnswerView ask(@RequestBody AskRequest request) {
        return answers.ask(caller(), request == null ? null : request.question(),
                request == null ? null : request.workspaceIds());
    }

    /** L'utilisateur courant, s'il a le droit d'Atelier (403 sinon). */
    private UUID caller() {
        atelierAccess.requireAccess();
        return currentUser.requireId();
    }
}
