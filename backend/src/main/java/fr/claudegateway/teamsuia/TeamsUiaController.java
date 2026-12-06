package fr.claudegateway.teamsuia;

import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import fr.claudegateway.atelier.AtelierAccessService;
import fr.claudegateway.auth.CurrentUser;

/**
 * « Teams lisible : oui / non » dans la carte du poste (F-283 / SF-283-02). Droit Forge exigé ; cloisonnement
 * {@code user_id} porté par le service ({@code requireOwned}).
 */
@RestController
@RequestMapping("/runner-hosts/{hostId}/teams-uia")
public class TeamsUiaController {

    private final TeamsUiaService service;
    private final CurrentUser currentUser;
    private final AtelierAccessService atelierAccess;

    public TeamsUiaController(TeamsUiaService service, CurrentUser currentUser, AtelierAccessService atelierAccess) {
        this.service = service;
        this.currentUser = currentUser;
        this.atelierAccess = atelierAccess;
    }

    /** Ce que l'écran peut dire sans appeler le poste. */
    @GetMapping
    public TeamsUiaService.Availability availability(@PathVariable("hostId") UUID hostId) {
        atelierAccess.requireAccess();
        return service.availability(currentUser.requireId(), hostId);
    }

    /** Une vraie lecture, dont seul le verdict revient. */
    @PostMapping("/test")
    public TeamsUiaService.TestResult test(@PathVariable("hostId") UUID hostId) {
        atelierAccess.requireAccess();
        return service.test(currentUser.requireId(), hostId);
    }
}
