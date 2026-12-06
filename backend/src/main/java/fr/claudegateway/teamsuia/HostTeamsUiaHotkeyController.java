package fr.claudegateway.teamsuia;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import fr.claudegateway.atelier.AtelierAccessService;
import fr.claudegateway.auth.CurrentUser;
import fr.claudegateway.shared.error.ErrorResponse;

/** Réglage du raccourci Teams dans la carte du poste (F-283 / SF-283-04). Droit Forge exigé. */
@RestController
@RequestMapping("/runner-hosts/{hostId}/teams-uia/hotkey")
public class HostTeamsUiaHotkeyController {

    private final TeamsUiaHotkeyService service;
    private final CurrentUser currentUser;
    private final AtelierAccessService atelierAccess;

    public HostTeamsUiaHotkeyController(TeamsUiaHotkeyService service, CurrentUser currentUser,
            AtelierAccessService atelierAccess) {
        this.service = service;
        this.currentUser = currentUser;
        this.atelierAccess = atelierAccess;
    }

    @GetMapping
    public TeamsUiaHotkeyService.Settings settings(@PathVariable("hostId") UUID hostId) {
        atelierAccess.requireAccess();
        return service.settings(currentUser.requireId(), hostId);
    }

    @PutMapping
    public TeamsUiaHotkeyService.Settings update(@PathVariable("hostId") UUID hostId,
            @RequestBody TeamsUiaHotkeyService.Update update) {
        atelierAccess.requireAccess();
        if (update == null) {
            throw new TeamsUiaException("invalid_input", "Corps de requête manquant.");
        }
        return service.update(currentUser.requireId(), hostId, update);
    }

    @ExceptionHandler(TeamsUiaException.class)
    public ResponseEntity<ErrorResponse> handle(TeamsUiaException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(new ErrorResponse(ex.code(), ex.getMessage()));
    }
}
