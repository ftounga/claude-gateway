package fr.claudegateway.atelier.factcheck;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * <b>« Fermé », « joignable », « sans WAF »… sur un seul test</b> (F-312 / SF-312-03). Un constat d'exposition ou de
 * protection demande deux voies de lecture et un témoin (cible connue bonne ou mauvaise). Pur, littéral.
 */
public final class Findings {

    static final int MAX_CHARS = 160;

    private enum Way {
        REQUETE, CONFIGURATION, AUTRE_ACCES
    }

    private static final int I = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    private static final Pattern LINK = Pattern.compile("\\]\\(https?://[^)]*\\)");
    private static final Pattern SENTENCE = Pattern.compile("(?<=[.!?;])\\s+|\\R+");
    /** Un nom d'hôte, une adresse, ou une chose qu'on expose ou protège. */
    private static final Pattern HOST = Pattern.compile(
            "\\b\\d{1,3}(?:\\.\\d{1,3}){3}\\b|\\b(?:[a-z0-9-]+\\.)+(?:fr|com|net|io|org|eu|local|internal)\\b", I);
    private static final Pattern THING = Pattern.compile("(?<![\\p{L}\\d])(?:LBs?|ALBs?|VIPs?|AppGW|Application Gateways?"
            + "|APIs?|NSG|ports?|WAF|sites?|App Services?|Function App|CloudFront|URLs?|backends?"
            + "|origines?|origins?)(?![\\p{L}\\d])", I);
    private static final String BE = "(?:est|sont|reste(?:nt)?|is|are|still)\\s+(?:(?:bien|encore|toujours|désormais|maintenant|now|still|not|no longer|plus|pas)\\s+){0,2}";
    private static final Pattern CLAIM = Pattern.compile("(?<!\\p{L})(?:"
            + BE + "(?:ouvert|fermé|protégé|corrigé|exposé)e?s?(?!\\p{L})"
            + "|" + BE + "(?:joignable|injoignable|contournable)s?"
            + "|" + BE + "(?:open|closed|fixed|protected|reachable|unreachable|exposed)\\b"
            + "|:\\s*(?:ouvert|fermé|corrigé|protégé)e?s?(?!\\p{L})"
            + "|(?:sans|aucun|pas de|without|no)\\s+WAF(?!\\p{L})"
            + "|ne\\s+répond(?:ent)?\\s+plus|(?:répond|passe)(?:ent|nt)?\\s+(?:encore|toujours)|répond(?:ent)?\\s+(?:aussi\\s+)?en\\s+direct"
            + "|answers?\\s+(?:HTTPS?\\s+)?direct)", I);
    private static final Pattern RESERVE = Pattern.compile("(?:à|reste à) (?:confirmer|vérifier|revérifier)"
            + "|non (?:vérifié|confirmé)|pas (?:encore )?(?:vérifié|confirmé)|un seul (?:test|constat)|sous réserve"
            + "|to be confirmed|not (?:yet )?(?:verified|confirmed)|single test", I);

    private static final Pattern REQUEST = Pattern.compile("(?<![\\w-])(?:curl|wget|nc|ncat|nmap|telnet|Test-NetConnection"
            + "|Invoke-WebRequest|openssl s_client|requests\\.(?:get|post|head|request)|urlopen|create_connection)", I);
    private static final Pattern CONFIG = Pattern.compile("(?<![\\w./-])(?:aws|az|gcloud|kubectl|terraform|oci)\\s+[a-z]"
            + "|/api/config/|management\\.azure\\.com|graph\\.microsoft\\.com|boto3", I);
    private static final Pattern OTHER_ACCESS = Pattern.compile("--proxy\\b|--noproxy|--interface|--resolve"
            + "|(?<![\\w-])(?:dig|nslookup|getent|host)\\s|hors[ -]\\p{L}+|cloudshell|check-host", I);
    private static final Pattern WITNESS = Pattern.compile("t[ée]moin|contrôle (?:positif|négatif)|known[- ](?:good|bad)"
            + "|192\\.0\\.2\\.\\d|198\\.51\\.100\\.\\d|203\\.0\\.113\\.\\d|\\.invalid\\b|example\\.(?:com|org|net)", I);

    private Findings() {
    }

    /**
     * Le premier constat du message que rien n'étaye assez, ou {@code null}.
     *
     * @param commands entrées des appels d'outils aboutis de la fenêtre
     */
    public static String unsupported(String body, List<String> commands) {
        String text = LINK.matcher(body == null ? "" : body).replaceAll("]");
        for (String sentence : SENTENCE.split(text)) {
            if (!sentence.contains("?") && !RESERVE.matcher(sentence).find() && CLAIM.matcher(sentence).find()
                    && (HOST.matcher(sentence).find() || THING.matcher(sentence).find())) {
                return supported(commands) ? null : cut(sentence.strip());
            }
        }
        return null;
    }

    private static boolean supported(List<String> commands) {
        Set<Way> ways = EnumSet.noneOf(Way.class);
        boolean witness = false;
        for (String in : commands) {
            boolean request = REQUEST.matcher(in).find();
            boolean config = CONFIG.matcher(in).find();
            if (!request && !config) {
                continue;
            }
            ways.add(config ? Way.CONFIGURATION : Way.REQUETE);
            if (OTHER_ACCESS.matcher(in).find()) {
                ways.add(Way.AUTRE_ACCES);
            }
            witness |= WITNESS.matcher(in).find();
        }
        return ways.size() >= 2 && witness;
    }

    private static String cut(String text) {
        String flat = text.replaceAll("\\s+", " ");
        return flat.length() > MAX_CHARS ? flat.substring(0, MAX_CHARS) + "…" : flat;
    }
}
