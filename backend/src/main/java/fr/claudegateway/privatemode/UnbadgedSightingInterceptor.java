package fr.claudegateway.privatemode;

import org.springframework.http.HttpHeaders;
import org.springframework.lang.NonNull;
import org.springframework.web.servlet.HandlerInterceptor;

import fr.claudegateway.auth.CurrentUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Note les <b>appareils vus sans badge</b> (F-289 / SF-289-01) : une requête authentifiée (navigateur, PWA ou
 * WebView du compagnon), venue d'Internet (le service vocal appelle depuis le cluster), qui n'apporte aucun badge
 * valide. Sert d'avertissement à l'activation du mode privé. Jamais bloquant : une erreur ici ne coûte qu'une note manquée.
 */
public class UnbadgedSightingInterceptor implements HandlerInterceptor {

    private final DeviceBadgeService service;
    private final CurrentUser currentUser;

    public UnbadgedSightingInterceptor(DeviceBadgeService service, CurrentUser currentUser) {
        this.service = service;
        this.currentUser = currentUser;
    }

    @Override
    public boolean preHandle(@NonNull HttpServletRequest request, @NonNull HttpServletResponse response,
            @NonNull Object handler) {
        try {
            if (!ClusterTraffic.cameThroughIngress(request)) {
                return true;
            }
            currentUser.id().ifPresent(userId -> {
                if (service.resolveValid(request).isEmpty()) {
                    service.recordSighting(userId, request.getHeader(HttpHeaders.USER_AGENT));
                }
            });
        } catch (RuntimeException ignored) {
            // Une note manquée ne doit jamais faire échouer la requête.
        }
        return true;
    }
}
