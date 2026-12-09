package fr.claudegateway.pages;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * <b>Un site réaliste de 43 pages</b> (F-290) : la forme de l'audit produit par {@code gen_reports.py} — un tableau de
 * bord d'entrée, {@code findings.html} (référencé par toutes les pages, avec des ancres {@code F-n}),
 * {@code policy.html}, et 40 pages de compte qui se lient entre elles et vers des ancres. Une feuille de style et
 * une image partagées ; un lien volontairement cassé ({@code missing.html}). Aucun CDN.
 */
final class SiteFixture {

    /** Nombre de pages HTML du site, entrée comprise. */
    static final int PAGES = 43;

    /** Nombre de constats (ancres {@code F-1}…{@code F-n} de {@code findings.html}). */
    static final int FINDINGS = 60;

    /** Le lien volontairement cassé. */
    static final String BROKEN = "missing.html";

    private static final Pattern HREF = Pattern.compile("href=\"([^\"]+)\"");

    private SiteFixture() {
    }

    /** Le nom de la page de compte {@code i} (1 à 40). */
    static String account(int i) {
        return "account-" + String.format("%02d", i) + ".html";
    }

    /** Le point d'entrée, {@code dashboard.html}. */
    static String dashboard() {
        StringBuilder rows = new StringBuilder();
        for (int i = 1; i <= 40; i++) {
            rows.append("<tr><td><a href=\"").append(account(i)).append("\">Compte ").append(i)
                    .append("</a></td><td><a href=\"findings.html#F-").append(i).append("\">F-").append(i)
                    .append("</a></td></tr>");
        }
        return page("Tableau de bord", "<h1 id=\"top\">Audit AWS — campagne du 08/12</h1>"
                + "<img src=\"logo.png\" alt=\"logo\"><p><a href=\"findings.html\">Tous les constats</a> · "
                + "<a href=\"policy.html#scope\">Périmètre</a> · <a href=\"" + BROKEN + "\">Annexe</a></p>"
                + "<table>" + rows + "</table>");
    }

    /** {@code findings.html}, avec ses ancres. */
    static String findings() {
        StringBuilder body = new StringBuilder("<h1>Constats</h1><p><a href=\"dashboard.html\">Retour</a></p>");
        for (int f = 1; f <= FINDINGS; f++) {
            body.append("<section id=\"F-").append(f).append("\"><h2>F-").append(f).append("</h2><p>Voir <a href=\"")
                    .append(account(1 + (f % 40))).append("\">le compte</a> et <a href=\"#F-")
                    .append(1 + (f % FINDINGS)).append("\">le constat lié</a>.</p></section>");
        }
        return page("Constats", body.toString());
    }

    /** {@code policy.html}. */
    static String policy() {
        return page("Politique", "<h1 id=\"scope\">Périmètre</h1><p><a href=\"./findings.html#F-3\">F-3</a></p>"
                + "<pre class=\"mermaid\">flowchart LR\n  A --> B</pre>");
    }

    /** La page de compte {@code i}. */
    static String accountPage(int i) {
        String next = account(i == 40 ? 1 : i + 1);
        return page("Compte " + i, "<h1 id=\"top\">Compte " + i + "</h1><img src=\"logo.png\" alt=\"\">"
                + "<p><a href=\"dashboard.html\">Tableau de bord</a> · <a href=\"" + next + "\">Suivant</a> · "
                + "<a href=\"findings.html#F-" + i + "\">F-" + i + "</a> · <a href=\"findings.html#F-"
                + (i + 20) + "\">F-" + (i + 20) + "</a> · <a href=\"policy.html\">Politique</a> · "
                + "<a href=\"#top\">Haut</a></p>");
    }

    /** Toutes les pages sœurs (hors entrée), plus la feuille de style et l'image : nom → octets. */
    static Map<String, byte[]> sisters() {
        Map<String, byte[]> files = new LinkedHashMap<>();
        files.put("dashboard.html", bytes(dashboard()));
        files.put("findings.html", bytes(findings()));
        files.put("policy.html", bytes(policy()));
        for (int i = 1; i <= 40; i++) {
            files.put(account(i), bytes(accountPage(i)));
        }
        files.put("style.css", bytes("body{font-family:Inter,sans-serif}"));
        files.put("logo.png", new byte[] { (byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 0, 0, 0, 13 });
        return files;
    }

    /** Les liens {@code href} d'un document. */
    static List<String> hrefs(String html) {
        List<String> out = new ArrayList<>();
        Matcher m = HREF.matcher(html);
        while (m.find()) {
            out.add(m.group(1));
        }
        return out;
    }

    private static String page(String title, String body) {
        return "<!doctype html><html lang=\"fr\"><head><meta charset=\"utf-8\"><title>" + title
                + "</title><link rel=\"stylesheet\" href=\"style.css\"></head><body>" + body + "</body></html>";
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
