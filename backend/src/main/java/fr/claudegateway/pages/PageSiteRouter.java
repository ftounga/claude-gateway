package fr.claudegateway.pages;

import java.nio.charset.StandardCharsets;

/**
 * <b>Le routeur d'un site, injecté à la livraison</b> (F-291 / SF-291-01, cadrage D3).
 *
 * <h2>Pourquoi un routeur et pas une réécriture des liens</h2>
 *
 * <p>Sous {@link PageContentPolicy}, un lien relatif ({@code findings.html}) d'une page servie sous
 * {@code /p/{jeton}/} résout déjà vers {@code /p/{jeton}/findings.html}, et rien dans la politique n'interdit à un
 * cadre en origine opaque de se naviguer lui-même : contrairement aux images ({@code img-src 'self'} bloqué, d'où
 * {@link PageImageInliner}), les liens <b>marchent tels quels</b>. Ce qui manque est ailleurs : le ticket de l'écran
 * dure dix minutes, et l'application ne peut pas lire l'adresse d'un cadre en origine opaque.</p>
 *
 * <h2>Ce que fait le script</h2>
 *
 * <ul>
 *   <li>Hors d'un cadre : rien.</li>
 *   <li>Il annonce au parent la page affichée — {@code {cgSite:'at', file, hash}} — au chargement et à chaque
 *       changement d'ancre. Rien d'autre ne sort : un nom de fichier et une ancre.</li>
 *   <li>Si, et seulement si, le parent a répondu {@code {cgSite:'host'}}, il lui confie les clics vers une
 *       <b>autre</b> page {@code .html} du même dossier : {@code {cgSite:'go', file, hash}}. L'écran demande alors
 *       un ticket frais et ouvre la cible. Sans hôte (page partagée, vignette), la navigation reste celle du
 *       navigateur.</li>
 * </ul>
 *
 * <p>Le script est en ligne ({@code script-src 'unsafe-inline'}, déjà permis aux pages) et n'utilise aucune sortie
 * réseau. Il n'est posé <b>que</b> dans les pages d'un site : une page simple reste octet pour octet identique.</p>
 */
public final class PageSiteRouter {

    /** Marqueur de la balise injectée : il rend l'injection idempotente. */
    static final String MARKER = "data-cg-site-router";

    /** Le script, sans dépendance, compatible avec tout navigateur récent. */
    static final String SCRIPT = "<script " + MARKER + ">(function(){"
            + "if(window.parent===window)return;"
            + "var path=location.pathname,dir=path.slice(0,path.lastIndexOf('/')+1),file=path.slice(dir.length),"
            + "hosted=false;"
            + "function say(m){try{window.parent.postMessage(m,'*');}catch(e){}}"
            + "function at(){say({cgSite:'at',file:file,hash:location.hash||''});}"
            + "window.addEventListener('message',function(e){"
            + "if(e.source===window.parent&&e.data&&e.data.cgSite==='host'){hosted=true;}});"
            + "window.addEventListener('hashchange',at);"
            + "document.addEventListener('click',function(e){"
            + "if(!hosted||e.defaultPrevented||e.button!==0||e.metaKey||e.ctrlKey||e.shiftKey||e.altKey)return;"
            + "var a=e.target&&e.target.closest?e.target.closest('a[href]'):null;"
            + "if(!a||(a.getAttribute('target')&&a.getAttribute('target')!=='_self'))return;"
            + "var u;try{u=new URL(a.getAttribute('href'),location.href);}catch(x){return;}"
            + "if(u.origin!==location.origin||u.pathname.slice(0,dir.length)!==dir)return;"
            + "var f=u.pathname.slice(dir.length);"
            + "if(f.indexOf('/')>=0||!/^[A-Za-z0-9][A-Za-z0-9._-]*\\.html$/i.test(f))return;"
            + "if(f===file||(file===''&&f==='index.html'))return;"
            + "e.preventDefault();say({cgSite:'go',file:f,hash:u.hash||''});});"
            + "at();})();</script>";

    private PageSiteRouter() {
    }

    /**
     * Pose le routeur juste avant le dernier {@code </body>}, ou en fin de document s'il n'y en a pas. Une page qui
     * le porte déjà est rendue telle quelle.
     */
    public static byte[] inject(byte[] html) {
        if (html == null) {
            return null;
        }
        String source = new String(html, StandardCharsets.UTF_8);
        return inject(source).getBytes(StandardCharsets.UTF_8);
    }

    /** La même opération sur une chaîne. */
    public static String inject(String html) {
        if (html == null) {
            return null;
        }
        if (html.contains(MARKER)) {
            return html;
        }
        int body = lastIndexOfIgnoreCase(html, "</body>");
        if (body < 0) {
            return html + SCRIPT;
        }
        return html.substring(0, body) + SCRIPT + html.substring(body);
    }

    /** Sans passer le document en minuscules : certaines lettres y changeraient de longueur, et l'indice avec. */
    private static int lastIndexOfIgnoreCase(String text, String needle) {
        for (int i = text.length() - needle.length(); i >= 0; i--) {
            if (text.regionMatches(true, i, needle, 0, needle.length())) {
                return i;
            }
        }
        return -1;
    }
}
