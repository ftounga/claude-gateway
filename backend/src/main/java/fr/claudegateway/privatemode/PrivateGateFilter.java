package fr.claudegateway.privatemode;

import java.io.IOException;
import java.util.Optional;

import org.springframework.lang.NonNull;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * <b>La garde du mode privé</b> (F-289 / SF-289-02). Filtre servlet de plus haute priorité, AVANT
 * {@code springSecurityFilterChain} et toutes ses chaînes : il voit tout {@code /api/**} — y compris la poignée de main
 * WebSocket du runner, les flux, les erreurs — et la sous-requête {@code auth_request} du nginx du frontend
 * ({@code GET /private-gate/check}), si bien qu'une seule décision couvre l'API ET le statique.
 *
 * <p>Ordre des questions (cadrage §3, §9) : mode désactivé → passe ; trafic interne au cluster → passe ; chemin
 * exempté → passe sous enveloppe (un refus devient la 404 neutre), sauf si un badge valide l'accompagne ; badge
 * valide → passe ; sinon → <b>404 neutre</b>, sans rien appeler d'autre.</p>
 *
 * <p>Il ne lit ni ne pose aucun {@code SecurityContext} : le badge ne prouve pas QUI, seulement QUEL APPAREIL.</p>
 */
public class PrivateGateFilter extends OncePerRequestFilter {

    private final PrivateModeService mode;
    private final DeviceBadgeService badges;

    public PrivateGateFilter(PrivateModeService mode, DeviceBadgeService badges) {
        this.mode = mode;
        this.badges = badges;
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request, @NonNull HttpServletResponse response,
            @NonNull FilterChain chain) throws ServletException, IOException {
        if (!mode.isActive() || !ClusterTraffic.cameThroughIngress(request)) {
            chain.doFilter(request, response);
            return;
        }
        String path = pathWithinApplication(request);
        boolean exempt = PrivateGateExemptions.of(request.getMethod(), path).isPresent();
        // Un appel machine sans cookie (runner, Stripe, MCP) ne coûte aucune lecture en base.
        Optional<ApprovedDevice> device = exempt && DeviceBadges.read(request).isEmpty()
                ? Optional.empty() : badges.resolveValid(request);
        if (device.isPresent()) {
            badges.touch(device.get());
            chain.doFilter(request, response);
            return;
        }
        if (!exempt) {
            NeutralNotFound.write(response);
            return;
        }
        if (isWebSocketHandshake(request)) {
            // La poignée de main du runner (jeton vérifié par RunnerHandshakeInterceptor) : jamais enveloppée,
            // l'upgrade doit voir la réponse d'origine.
            chain.doFilter(request, response);
            return;
        }
        NeutralizingResponse wrapped = new NeutralizingResponse(response);
        try {
            chain.doFilter(request, wrapped);
        } catch (IOException | ServletException | RuntimeException e) {
            if (response.isCommitted()) {
                throw e;
            }
            NeutralNotFound.write(response);
            return;
        }
        if (wrapped.isBlocked()) {
            NeutralNotFound.write(response);
        } else {
            wrapped.flushIfPassing();
        }
    }

    private static boolean isWebSocketHandshake(HttpServletRequest request) {
        String upgrade = request.getHeader("Upgrade");
        return "GET".equals(request.getMethod()) && upgrade != null && upgrade.equalsIgnoreCase("websocket");
    }

    /** Le chemin sans le context-path ({@code /api/runner/poll} ⇒ {@code /runner/poll}). */
    static String pathWithinApplication(HttpServletRequest request) {
        String uri = request.getRequestURI() == null ? "" : request.getRequestURI();
        String context = request.getContextPath() == null ? "" : request.getContextPath();
        return !context.isEmpty() && uri.startsWith(context) ? uri.substring(context.length()) : uri;
    }
}
