package fr.claudegateway.reunion;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import fr.claudegateway.auth.CurrentUser;
import fr.claudegateway.reunion.ReunionDtos.BriefView;
import fr.claudegateway.reunion.ReunionDtos.PrepareRequest;
import fr.claudegateway.reunion.ReunionDtos.PrepareResult;
import fr.claudegateway.reunion.ReunionDtos.ScheduleRequest;
import fr.claudegateway.reunion.ReunionDtos.SubjectView;

/**
 * <b>Le mode réunion</b> (F-306) : la fiche du matin (SF-306-01). Aucun appel ne porte d'identifiant de compte : tout
 * part du principal.
 */
@RestController
@RequestMapping("/reunion")
public class ReunionController {

    private final MeetingBriefService briefs;
    private final CurrentUser currentUser;

    public ReunionController(MeetingBriefService briefs, CurrentUser currentUser) {
        this.briefs = briefs;
        this.currentUser = currentUser;
    }

    /** Les sujets possibles, leur routine de fiche et leur dernière fiche. */
    @GetMapping("/subjects")
    public List<SubjectView> subjects() {
        return briefs.subjects(currentUser.requireId());
    }

    /** La dernière fiche de chaque sujet. */
    @GetMapping("/briefs")
    public List<BriefView> latestBriefs() {
        return briefs.briefs(currentUser.requireId());
    }

    /** Programmer la fiche du matin sur les sujets cochés. */
    @PutMapping("/schedule")
    public List<SubjectView> schedule(@RequestBody ScheduleRequest request) {
        return briefs.schedule(currentUser.requireId(), request == null ? null : request.workspaceIds(),
                request == null ? null : request.runTime());
    }

    /** Préparer maintenant la fiche des sujets donnés. */
    @PostMapping("/briefs/prepare")
    public List<PrepareResult> prepare(@RequestBody PrepareRequest request) {
        return briefs.prepare(currentUser.requireId(), request == null ? null : request.workspaceIds());
    }
}
