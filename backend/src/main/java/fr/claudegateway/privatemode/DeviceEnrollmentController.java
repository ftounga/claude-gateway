package fr.claudegateway.privatemode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import fr.claudegateway.auth.CurrentUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Ajouter un appareil (F-289 / SF-289-03).
 *
 * <ul>
 *   <li>{@code POST /devices/enrollment-links} (session) : émet un lien à usage unique de 10 min et son QR code ;</li>
 *   <li>{@code GET /devices/enroll/{jeton}} (sans session) : la page « Approuver cet appareil » — ne consomme rien ;</li>
 *   <li>{@code POST /devices/enroll/{jeton}} : consomme le jeton, pose le badge, renvoie à l'accueil ;</li>
 *   <li>{@code GET|POST /devices/recover/{code}} : idem avec le code de secours.</li>
 * </ul>
 * Jeton ou code inconnu, expiré, déjà utilisé : la 404 neutre — exactement ce que voit un visiteur sans badge.
 */
@RestController
public class DeviceEnrollmentController {

    private final DeviceEnrollmentService service;
    private final CurrentUser currentUser;

    public DeviceEnrollmentController(DeviceEnrollmentService service, CurrentUser currentUser) {
        this.service = service;
        this.currentUser = currentUser;
    }

    @PostMapping("/devices/enrollment-links")
    public DeviceEnrollmentService.IssuedLink create() {
        return service.create(currentUser.requireId());
    }

    @GetMapping("/devices/enroll/{token}")
    public void showLink(@PathVariable String token, HttpServletResponse response) throws IOException {
        Optional<java.time.OffsetDateTime> until = service.usableUntil(token);
        if (until.isEmpty()) {
            NeutralNotFound.write(response);
            return;
        }
        writePage(response, ApprovalPage.forLink(until.get()));
    }

    @PostMapping("/devices/enroll/{token}")
    public void enroll(@PathVariable String token, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        if (!service.enroll(token, request, response)) {
            NeutralNotFound.write(response);
            return;
        }
        redirectHome(response);
    }

    @GetMapping("/devices/recover/{code}")
    public void showRecovery(@PathVariable String code, HttpServletResponse response) throws IOException {
        if (!service.recoveryUsable(code)) {
            NeutralNotFound.write(response);
            return;
        }
        writePage(response, ApprovalPage.forRecovery());
    }

    @PostMapping("/devices/recover/{code}")
    public void recover(@PathVariable String code, HttpServletRequest request, HttpServletResponse response)
            throws IOException {
        if (!service.recover(code, request, response)) {
            NeutralNotFound.write(response);
            return;
        }
        redirectHome(response);
    }

    private static void writePage(HttpServletResponse response, String html) throws IOException {
        byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
        response.setStatus(HttpServletResponse.SC_OK);
        response.setContentType("text/html;charset=UTF-8");
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setHeader("Referrer-Policy", ApprovalPage.REFERRER_POLICY);
        response.setHeader("X-Robots-Tag", "noindex, nofollow");
        response.setContentLength(bytes.length);
        response.getOutputStream().write(bytes);
    }

    /** 303 vers l'accueil : le badge vient d'être posé dans cette même réponse. */
    private static void redirectHome(HttpServletResponse response) {
        response.setStatus(HttpServletResponse.SC_SEE_OTHER);
        response.setHeader(HttpHeaders.LOCATION, "/");
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
    }
}
