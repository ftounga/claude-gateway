package fr.claudegateway.runner.process;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import fr.claudegateway.atelier.AtelierAccessService;
import fr.claudegateway.auth.CurrentUser;

/**
 * <b>Les process de fond, vus par l'écran</b> (F-293 / SF-293-01) : {@code GET /api/processes}. Ceux du compte
 * connecté seulement — en cours, ou finis depuis 24 h — filtrables par poste et par sujet. Sous la garde du mode
 * privé (F-289) comme tout {@code /api/**} : aucune exemption.
 */
@RestController
public class BackgroundProcessController {

    /** La réponse : l'heure du serveur (pour calculer les durées à l'affichage) et la liste. */
    public record ProcessesResponse(OffsetDateTime now, List<BackgroundProcessView> processes) {
    }

    private final BackgroundProcessService service;
    private final BackgroundProcessStopService stopService;
    private final CurrentUser currentUser;
    private final AtelierAccessService atelierAccess;
    private final java.time.Clock clock;

    public BackgroundProcessController(BackgroundProcessService service, BackgroundProcessStopService stopService,
            CurrentUser currentUser, AtelierAccessService atelierAccess, java.time.Clock clock) {
        this.service = service;
        this.stopService = stopService;
        this.currentUser = currentUser;
        this.atelierAccess = atelierAccess;
        this.clock = clock;
    }

    @GetMapping("/processes")
    public ProcessesResponse list(@RequestParam(value = "hostId", required = false) UUID hostId,
            @RequestParam(value = "workspaceId", required = false) UUID workspaceId) {
        atelierAccess.requireRunnerAccess();
        return new ProcessesResponse(OffsetDateTime.now(clock),
                service.list(currentUser.requireId(), hostId, workspaceId));
    }

    /**
     * F-308 / SF-308-05 — « Tout arrêter » : arrête toutes les commandes de fond du terminal du sujet. Le sujet
     * est chargé sous {@code requireOwned} (isolation) dans le service ; l'issue est neutre, jamais une stacktrace.
     */
    @PostMapping("/processes/stop-all")
    public BackgroundProcessStopService.StopAllResponse stopAll(@RequestParam("workspaceId") UUID workspaceId) {
        atelierAccess.requireRunnerAccess();
        return stopService.stopAll(currentUser.requireId(), workspaceId);
    }
}
