package fr.claudegateway.pages;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Le routeur d'un site, injecté à la livraison (F-290 / SF-290-01, cadrage D3). */
class PageSiteRouterTest {

    @Test
    @DisplayName("posé juste avant le dernier </body>, quelle que soit la casse")
    void beforeClosingBody() {
        String out = PageSiteRouter.inject("<html><body><p>a</p></BODY></html>");

        assertThat(out).startsWith("<html><body><p>a</p>" + PageSiteRouter.SCRIPT).endsWith("</BODY></html>");
    }

    @Test
    @DisplayName("sans </body> : en fin de document ; et idempotent")
    void appendedAndIdempotent() {
        String once = PageSiteRouter.inject("<p>fragment</p>");

        assertThat(once).isEqualTo("<p>fragment</p>" + PageSiteRouter.SCRIPT);
        assertThat(PageSiteRouter.inject(once)).isEqualTo(once);
    }

    @Test
    @DisplayName("les lettres dont la minuscule change de longueur ne décalent pas l'insertion")
    void unicodeSafe() {
        byte[] out = PageSiteRouter.inject("<body>İstanbul</body>".getBytes(StandardCharsets.UTF_8));

        assertThat(new String(out, StandardCharsets.UTF_8))
                .isEqualTo("<body>İstanbul" + PageSiteRouter.SCRIPT + "</body>");
    }

    @Test
    @DisplayName("le script : seulement dans un cadre ; annonce 'at' ; ne confie 'go' qu'après 'host' ; aucune sortie réseau")
    void scriptContract() {
        String script = PageSiteRouter.SCRIPT;

        assertThat(script).contains("if(window.parent===window)return;");
        assertThat(script).contains("cgSite:'at'").contains("cgSite:'go'").contains("e.data.cgSite==='host'");
        assertThat(script).contains("if(!hosted");
        assertThat(script).contains("e.source===window.parent");
        // Une ancre de la page affichée reste une navigation native.
        assertThat(script).contains("if(f===file");
        for (String network : new String[] { "fetch(", "XMLHttpRequest", "WebSocket", "sendBeacon", "import(" }) {
            assertThat(script).doesNotContain(network);
        }
        assertThat(PageContentPolicy.CSP).contains("script-src 'unsafe-inline'");
    }
}
