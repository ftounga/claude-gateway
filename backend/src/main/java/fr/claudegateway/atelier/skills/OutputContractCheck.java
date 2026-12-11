package fr.claudegateway.atelier.skills;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * <b>Le contrôle mécanique de la sortie d'un tour</b> (F-296 / SF-296-06) : compare la réponse aux faits du tour,
 * sans IA. Chaque écart est un <b>KO</b> nommé ; aucun KO = contrat tenu.
 * <ol>
 *   <li>(a) la commande de contrôle a rendu 0 ;</li>
 *   <li>(b) chaque ligne {@code message} du fichier d'actions a un bloc {@code ```message} qui porte sa clé, et
 *   chaque autre ligne figure dans la réponse par sa clé ;</li>
 *   <li>(c) chaque page déclarée a été publiée pendant le tour ;</li>
 *   <li>(d) un accès refusé (HTTP 401/403) dans une sortie d'outil du tour est cité « non concluant » ;</li>
 *   <li>(e) chaque attente ouverte de l'utilisateur sur ce poste qui porte une clé de ticket figure dans la
 *   réponse.</li>
 * </ol>
 * <p>La <b>clé</b> d'une ligne est sa première clé de ticket ({@code ABC-123}) ; à défaut, son texte après la
 * catégorie (60 caractères au plus). Comparaisons sans casse, espaces réduits. Pur.</p>
 */
public final class OutputContractCheck {

    /** Plafond de KO rendus (la liste reste lisible). */
    public static final int MAX_KOS = 30;
    private static final int KEY_CHARS = 60;

    private static final Pattern TICKET = Pattern.compile("\\b[A-Z][A-Z0-9]+-\\d+\\b");
    private static final Pattern CATEGORY = Pattern.compile("^\\s*(?:[-*+]\\s+)?\\[?([\\p{L}][\\p{L} _-]{0,30}?)\\]?\\s*[:|]\\s*(.*)$");
    private static final Pattern MESSAGE_BLOCK = Pattern.compile("```message\\s*\\n(.*?)```", Pattern.DOTALL);
    /** Un refus d'accès HTTP dans une sortie d'outil. */
    private static final Pattern ACCESS_REFUSED = Pattern.compile(
            "HTTP/[0-9.]+\\s+(401|403)\\b|\\b(401|403)\\s+(Unauthorized|Forbidden)\\b"
                    + "|\"status(?:Code)?\"\\s*:\\s*(401|403)\\b",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern NON_CONCLUSIVE = Pattern.compile("non[ -]concluant", Pattern.CASE_INSENSITIVE);

    private OutputContractCheck() {
    }

    /**
     * Les faits du tour. {@code controlExitCode} {@code null} = pas de commande déclarée ; {@code controlError}
     * non nul = la commande n'a pas pu être lancée. {@code actionsContent} {@code null} = pas de fichier déclaré ;
     * {@code actionsError} non nul = fichier illisible.
     */
    public record Facts(String reply, Integer controlExitCode, String controlError, String actionsFile,
            String actionsContent, String actionsError, List<String> publishedPages, List<String> toolOutputs,
            List<String> openUserActions) {

        public Facts {
            publishedPages = publishedPages == null ? List.of() : List.copyOf(publishedPages);
            toolOutputs = toolOutputs == null ? List.of() : List.copyOf(toolOutputs);
            openUserActions = openUserActions == null ? List.of() : List.copyOf(openUserActions);
        }
    }

    /** Les KO du tour, dans l'ordre (a) → (e) ; vide = contrat tenu. */
    public static List<String> kos(SkillOutputContract contract, Facts facts) {
        List<String> kos = new ArrayList<>();
        String reply = facts.reply() == null ? "" : facts.reply();
        String flatReply = flat(reply);
        // (a)
        if (contract.control() != null) {
            if (facts.controlError() != null) {
                kos.add("contrôle « " + contract.control() + " » non lancé : " + facts.controlError());
            } else if (facts.controlExitCode() == null || facts.controlExitCode() != 0) {
                kos.add("contrôle « " + contract.control() + " » : code de sortie "
                        + (facts.controlExitCode() == null ? "inconnu" : facts.controlExitCode()) + " (0 exigé)");
            }
        }
        // (b)
        if (contract.actionsFile() != null) {
            if (facts.actionsError() != null) {
                kos.add("fichier d'actions « " + facts.actionsFile() + " » illisible : " + facts.actionsError());
            } else {
                List<String> messages = messageBlocks(reply);
                for (String line : actionLines(facts.actionsContent())) {
                    Matcher category = CATEGORY.matcher(line);
                    String cat = category.matches() ? category.group(1).strip().toLowerCase(Locale.ROOT) : "";
                    String rest = category.matches() ? category.group(2) : line;
                    String key = keyOf(rest.isBlank() ? line : rest);
                    if (key.isEmpty()) {
                        continue;
                    }
                    if (cat.startsWith("message")) {
                        if (messages.stream().noneMatch(m -> flat(m).contains(flat(key)))) {
                            kos.add("message attendu sans bloc ```message : « " + shorten(line) + " »");
                        }
                    } else if (!flatReply.contains(flat(key))) {
                        kos.add("action absente de la réponse : « " + shorten(line) + " »");
                    }
                }
            }
        }
        // (c)
        for (String page : contract.pages()) {
            boolean published = facts.publishedPages().stream()
                    .anyMatch(p -> p != null && flat(p).contains(flat(page)));
            if (!published) {
                kos.add("page « " + page + " » non publiée pendant le tour");
            }
        }
        // (d)
        boolean refused = facts.toolOutputs().stream().anyMatch(o -> o != null && ACCESS_REFUSED.matcher(o).find());
        if (refused && !NON_CONCLUSIVE.matcher(reply).find()) {
            kos.add("un outil a reçu un refus d'accès (HTTP 401/403) et la réponse ne dit aucun point « non concluant »");
        }
        // (e)
        Set<String> seen = new LinkedHashSet<>();
        for (String action : facts.openUserActions()) {
            Matcher ticket = action == null ? null : TICKET.matcher(action);
            if (ticket == null || !ticket.find() || !seen.add(ticket.group())) {
                continue;
            }
            if (!flatReply.contains(flat(ticket.group()))) {
                kos.add("attente ouverte de ton côté absente de la réponse : « " + shorten(action) + " »");
            }
        }
        return kos.size() > MAX_KOS ? List.copyOf(kos.subList(0, MAX_KOS)) : List.copyOf(kos);
    }

    /** Les lignes d'action d'un fichier : non vides, hors titres {@code #}, commentaires et séparateurs. */
    static List<String> actionLines(String content) {
        if (content == null) {
            return List.of();
        }
        List<String> lines = new ArrayList<>();
        for (String line : content.split("\\R")) {
            String s = line.strip();
            if (s.isEmpty() || s.startsWith("#") || s.startsWith("<!--") || s.matches("[-=|:\\s]+")) {
                continue;
            }
            lines.add(s);
        }
        return lines;
    }

    static String keyOf(String text) {
        Matcher ticket = TICKET.matcher(text);
        if (ticket.find()) {
            return ticket.group();
        }
        String s = text.replaceAll("[*_`]", "").replaceAll("\\s+", " ").strip();
        return s.length() > KEY_CHARS ? s.substring(0, KEY_CHARS).strip() : s;
    }

    private static List<String> messageBlocks(String reply) {
        List<String> blocks = new ArrayList<>();
        Matcher m = MESSAGE_BLOCK.matcher(reply.replace("\r\n", "\n"));
        while (m.find()) {
            blocks.add(m.group(1));
        }
        return blocks;
    }

    private static String flat(String s) {
        return s == null ? "" : s.replaceAll("[*_`]", "").replaceAll("\\s+", " ").strip().toLowerCase(Locale.ROOT);
    }

    private static String shorten(String s) {
        String v = s.strip();
        return v.length() > 140 ? v.substring(0, 140) + "…" : v;
    }

    /** Le message de relance unique (mécanique F-121-05) : la liste des KO, à traiter avant de rendre la main. */
    public static String relaunchMessage(List<String> kos) {
        StringBuilder text = new StringBuilder("[Contrôle de sortie de la gateway] La réponse ne tient pas le "
                + "contrat de sortie du skill. Traite chaque point, puis rends la réponse complète (pas un "
                + "complément) :\n");
        kos.forEach(ko -> text.append("- ").append(ko).append('\n'));
        return text.toString();
    }

    /** Le bandeau joint à la réponse quand le KO persiste après la relance. */
    public static String incompleteBanner(List<String> kos) {
        StringBuilder text = new StringBuilder("\n\n---\n**INCOMPLET — contrôle de sortie** : la réponse ne tient "
                + "pas le contrat de sortie du skill (")
                .append(kos.size()).append(" écart(s)) :\n");
        kos.forEach(ko -> text.append("- ").append(ko).append('\n'));
        return text.toString();
    }
}
