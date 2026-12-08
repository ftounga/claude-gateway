package fr.claudegateway.privatemode;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import fr.claudegateway.auth.CurrentUser;
import fr.claudegateway.shared.error.ErrorResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Les appareils approuvés du compte (F-289 / SF-289-01). Toutes les routes exigent un JWT (chaîne principale) ;
 * toutes filtrent {@code user_id}.
 */
@RestController
public class DeviceController {

    private final DeviceBadgeService service;
    private final CurrentUser currentUser;

    public DeviceController(DeviceBadgeService service, CurrentUser currentUser) {
        this.service = service;
        this.currentUser = currentUser;
    }

    /** Le pré-badgeage : appelé par l'application à chaque chargement quand une session existe. */
    @PostMapping("/devices/badge")
    public BadgeResponse badge(HttpServletRequest request, HttpServletResponse response) {
        DeviceBadgeService.Ensured ensured = service.ensure(currentUser.requireId(), request, response,
                DeviceOrigin.PREBADGE);
        return new BadgeResponse(ensured.device().getId(), ensured.created());
    }

    /** Les appareils actifs du compte ; {@code current} désigne celui de la requête. */
    @GetMapping("/devices")
    public List<DeviceView> list(HttpServletRequest request) {
        UUID userId = currentUser.requireId();
        Optional<UUID> current = service.resolveValid(request).map(ApprovedDevice::getId);
        return service.list(userId).stream()
                .map(device -> DeviceView.of(device, current.map(device.getId()::equals).orElse(false)))
                .toList();
    }

    @PatchMapping("/devices/{id}")
    public DeviceView rename(@PathVariable UUID id, @RequestBody RenameRequest body, HttpServletRequest request) {
        ApprovedDevice device = service.rename(currentUser.requireId(), id, body == null ? null : body.label());
        boolean current = service.resolveValid(request).map(d -> d.getId().equals(device.getId())).orElse(false);
        return DeviceView.of(device, current);
    }

    @DeleteMapping("/devices/{id}")
    public ResponseEntity<Void> revoke(@PathVariable UUID id) {
        service.revoke(currentUser.requireId(), id);
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(DeviceNotFoundException.class)
    ResponseEntity<ErrorResponse> notFound(DeviceNotFoundException ex) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ErrorResponse("device_not_found", ex.getMessage()));
    }

    @ExceptionHandler(InvalidDeviceLabelException.class)
    ResponseEntity<ErrorResponse> invalidLabel(InvalidDeviceLabelException ex) {
        return ResponseEntity.badRequest().body(new ErrorResponse("invalid_label", ex.getMessage()));
    }

    /** Résultat du pré-badgeage. */
    public record BadgeResponse(UUID deviceId, boolean created) {
    }

    /** Renommage. */
    public record RenameRequest(String label) {
    }

    /** Un appareil tel que l'écran le montre (jamais l'empreinte du badge). */
    public record DeviceView(UUID id, String label, String userAgent, DeviceOrigin origin,
            OffsetDateTime createdAt, OffsetDateTime lastSeenAt, boolean current) {

        static DeviceView of(ApprovedDevice device, boolean current) {
            return new DeviceView(device.getId(), device.getLabel(), device.getUserAgent(), device.getOrigin(),
                    device.getCreatedAt(), device.getLastSeenAt(), current);
        }
    }
}
