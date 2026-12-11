package fr.claudegateway.atelier.routine.bench;

import java.util.List;
import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import fr.claudegateway.admin.AdminService;
import fr.claudegateway.auth.CurrentUser;

/**
 * <b>Le banc des routines</b>, côté administration (F-296 / SF-296-01) :
 * {@code POST /api/admin/routines/bench} note des réponses de routine contre une liste de manqués attendus.
 * Garde : {@link AdminService#assertAdmin()} (403) ; isolation {@code user_id} en plus — l'administrateur note
 * <b>ses</b> réponses.
 */
@RestController
@RequestMapping("/admin/routines/bench")
public class RoutineBenchAdminController {

    private final RoutineBenchService service;
    private final AdminService adminService;
    private final CurrentUser currentUser;

    public RoutineBenchAdminController(RoutineBenchService service, AdminService adminService,
            CurrentUser currentUser) {
        this.service = service;
        this.adminService = adminService;
        this.currentUser = currentUser;
    }

    /** Corps : un banc rangé ({@code fixture}) ou des cas fournis ({@code cases}), et les réponses à noter. */
    public record BenchRequest(String fixture, List<RoutineBenchCase> cases, List<UUID> messageIds) {
    }

    @PostMapping
    public RoutineBenchService.Report bench(@RequestBody(required = false) BenchRequest body) {
        adminService.assertAdmin();
        if (body == null) {
            throw new RoutineBenchException("Corps requis : fixture ou cases, et messageIds.", false);
        }
        return service.score(currentUser.requireId(), body.fixture(), body.cases(), body.messageIds());
    }

    /** La liste attendue d'un banc rangé, pour la relire avant de noter. */
    @GetMapping("/fixtures/{id}")
    public RoutineBenchService.Fixture fixture(@PathVariable String id) {
        adminService.assertAdmin();
        return service.fixture(id);
    }
}
