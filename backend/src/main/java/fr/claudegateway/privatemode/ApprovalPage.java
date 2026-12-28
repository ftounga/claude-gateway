package fr.claudegateway.privatemode;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * La page « Approuver cet appareil » (F-289 / SF-289-03), rendue au nouvel appareil qui ouvre un lien d'ajout ou le
 * lien de secours. Volontairement minimale : <b>aucun nom, aucune marque, aucune méta d'aperçu, aucun script</b> —
 * elle n'est servie qu'à qui tient un jeton valide, mais elle peut être vue par un aperçu de lien. Couleurs du design
 * system (navy {@code #0B1020}, orange {@code #E07B39}, fond {@code #F5F6FA}), police système Inter si présente.
 * Le bouton envoie un {@code POST} sur la même adresse : c'est lui seul qui consomme le jeton. Pur.
 */
public final class ApprovalPage {

    /**
     * L'origine seule, jamais le chemin (qui porte le jeton ou le code). Surtout pas {@code no-referrer} : le
     * navigateur enverrait {@code Origin: null} avec le bouton, et le filtre CORS refuserait l'approbation.
     */
    static final String REFERRER_POLICY = "strict-origin";

    private static final DateTimeFormatter HOUR = DateTimeFormatter.ofPattern("HH:mm");
    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");

    private ApprovalPage() {
    }

    /** La page pour un lien d'ajout valable jusqu'à {@code expiresAt}. */
    public static String forLink(OffsetDateTime expiresAt) {
        return render("Lien valable jusqu’à " + HOUR.format(expiresAt.atZoneSameInstant(PARIS)) + ", une seule fois.");
    }

    /** La page pour le code de secours. */
    public static String forRecovery() {
        return render("Code de secours : il reste valable jusqu’à la prochaine activation du mode privé.");
    }

    private static String render(String notice) {
        return "<!DOCTYPE html>\n<html lang=\"fr\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<meta name=\"robots\" content=\"noindex,nofollow\">"
                + "<meta name=\"referrer\" content=\"" + REFERRER_POLICY + "\">"
                + "<title>Approuver cet appareil</title><style>"
                + "body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;"
                + "background:#F5F6FA;color:#0F172A;font-family:Inter,system-ui,-apple-system,'Segoe UI',sans-serif}"
                + "main{background:#FFFFFF;border:1px solid #E2E8F0;border-radius:12px;padding:32px;max-width:420px;"
                + "margin:16px;box-shadow:0 4px 16px rgba(11,16,32,.08)}"
                + "h1{font-size:20px;margin:0 0 12px;color:#0B1020}p{margin:0 0 16px;line-height:1.5}"
                + ".notice{color:#64748B;font-size:14px}"
                + "button{background:#E07B39;color:#FFFFFF;border:0;border-radius:8px;padding:12px 20px;font-size:16px;"
                + "font-weight:600;cursor:pointer;width:100%}button:hover{background:#F0954F}"
                + "button:focus-visible{outline:3px solid #0B1020;outline-offset:2px}"
                + "</style></head><body><main><h1>Approuver cet appareil</h1>"
                + "<p>Ce navigateur pourra ouvrir le portail pendant un an, durée renouvelée à chaque visite. "
                + "Vous pourrez le retirer à tout moment depuis la liste des appareils.</p>"
                + "<p class=\"notice\">" + notice + "</p>"
                + "<form method=\"post\"><button type=\"submit\">Approuver cet appareil</button></form>"
                + "</main></body></html>\n";
    }
}
