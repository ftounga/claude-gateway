package fr.claudegateway.privatemode;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import fr.claudegateway.admin.AdminService;
import fr.claudegateway.auth.CurrentUser;
import fr.claudegateway.shared.error.ErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Le mode privé vu de l'écran (F-289 / SF-289-02) : la sous-requête de la garde du statique, l'état pour tout compte,
 * et l'interrupteur ADMIN avec ses avertissements.
 */
@RestController
public class PrivateModeController {

    /** Fenêtre des « appareils vus sans badge » montrés à l'activation. */
    static final int SIGHTINGS_DAYS = 14;

    private final PrivateModeService mode;
    private final DeviceBadgeService badges;
    private final AdminService adminService;
    private final CurrentUser currentUser;

    public PrivateModeController(PrivateModeService mode, DeviceBadgeService badges, AdminService adminService,
            CurrentUser currentUser) {
        this.mode = mode;
        this.badges = badges;
        this.adminService = adminService;
        this.currentUser = currentUser;
    }

    /**
     * La sous-requête {@code auth_request} du nginx du frontend (SF-289-04) : 204 vide. La garde a déjà décidé — une
     * requête qui arrive jusqu'ici a le droit de voir le statique.
     */
    @GetMapping("/private-gate/check")
    public ResponseEntity<Void> check() {
        return ResponseEntity.noContent().build();
    }

    /** L'état du mode, pour l'écran de tout compte. */
    @GetMapping("/private-mode")
    public Status status() {
        currentUser.requireId();
        return new Status(mode.isActive(), mode.isForcedOff());
    }

    /** L'écran d'activation (ADMIN) : état, appareils du compte, appareils vus sans badge des 14 derniers jours. */
    @GetMapping("/admin/private-mode")
    public AdminStatus adminStatus(HttpServletRequest request) {
        adminService.assertAdmin();
        UUID userId = currentUser.requireId();
        Optional<UUID> current = badges.resolveValid(request).map(ApprovedDevice::getId);
        List<DeviceController.DeviceView> devices = badges.list(userId).stream()
                .map(d -> DeviceController.DeviceView.of(d, current.map(d.getId()::equals).orElse(false)))
                .toList();
        List<Sighting> sightings = badges.recentSightings(userId, OffsetDateTime.now().minusDays(SIGHTINGS_DAYS))
                .stream()
                .map(s -> new Sighting(DeviceLabels.fromUserAgent(s.getUserAgent()), s.getUserAgent(),
                        s.getLastSeenAt()))
                .toList();
        return new AdminStatus(mode.isActive(), mode.isForcedOff(), mode.activatedAt(), devices, sightings,
                current.isPresent());
    }

    /** L'activation sûre : badge de cet appareil dans la même réponse, code de secours montré une seule fois. */
    @PostMapping("/admin/private-mode/activate")
    public PrivateModeService.Activation activate(HttpServletRequest request, HttpServletResponse response) {
        adminService.assertAdmin();
        return mode.activate(currentUser.requireId(), request, response);
    }

    @PostMapping("/admin/private-mode/deactivate")
    public Status deactivate() {
        adminService.assertAdmin();
        mode.deactivate();
        return new Status(mode.isActive(), mode.isForcedOff());
    }

    @ExceptionHandler(PrivateModeForcedOffException.class)
    ResponseEntity<ErrorResponse> forcedOff(PrivateModeForcedOffException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ErrorResponse("private_mode_forced_off", ex.getMessage()));
    }

    /** L'état du mode. */
    public record Status(boolean active, boolean forcedOff) {
    }

    /** Un appareil vu sans badge : il sera coupé si le mode est activé. */
    public record Sighting(String label, String userAgent, OffsetDateTime lastSeenAt) {
    }

    /** L'écran d'activation. */
    public record AdminStatus(boolean active, boolean forcedOff, OffsetDateTime activatedAt,
            List<DeviceController.DeviceView> devices, List<Sighting> sightings, boolean currentDeviceBadged) {
    }
}
