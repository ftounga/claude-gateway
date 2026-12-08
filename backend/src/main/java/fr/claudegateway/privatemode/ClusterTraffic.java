package fr.claudegateway.privatemode;

import jakarta.servlet.http.HttpServletRequest;

/**
 * D'où vient une requête (F-289, décision D12) : d'Internet, par l'ingress, ou de l'intérieur du cluster. Pur.
 *
 * <p>L'ingress-nginx pose <b>toujours</b> {@code X-Forwarded-For} et {@code X-Real-IP} ; le nginx du frontend les
 * transmet dans ses proxys et dans la sous-requête de la garde. Un client d'Internet peut en AJOUTER, jamais en
 * retirer. Une requête qui n'en porte aucun vient donc du cluster : sondes kubelet, service vocal
 * {@code jarvis-voice}, relais entre pods.</p>
 */
public final class ClusterTraffic {

    private ClusterTraffic() {
    }

    /** Vrai si la requête porte un en-tête de transfert : elle a traversé l'ingress (ou le nginx du frontend). */
    public static boolean cameThroughIngress(HttpServletRequest request) {
        return present(request, "X-Forwarded-For") || present(request, "X-Real-IP") || present(request, "Forwarded");
    }

    private static boolean present(HttpServletRequest request, String header) {
        String value = request.getHeader(header);
        return value != null && !value.isBlank();
    }
}
