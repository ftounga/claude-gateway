package fr.claudegateway.privatemode;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** F-289 / SF-289-03 — le QR code et la page d'approbation, sans contexte Spring. */
class QrSvgTest {

    @Test
    @DisplayName("Le QR code est un SVG carré, un seul chemin, sans script ni lien externe")
    void qrCodeIsPlainSvg() {
        String svg = QrSvg.render("https://portal.example/api/devices/enroll/" + "a".repeat(43));

        assertThat(svg).startsWith("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 ").endsWith("</svg>");
        assertThat(svg).containsOnlyOnce("<path").doesNotContain("<script").doesNotContain("href");
        String viewBox = svg.substring(svg.indexOf("viewBox=\"") + 9, svg.indexOf('"', svg.indexOf("viewBox=\"") + 9));
        String[] parts = viewBox.split(" ");
        assertThat(parts[2]).isEqualTo(parts[3]);
        assertThat(Integer.parseInt(parts[2])).isGreaterThanOrEqualTo(25);
    }

    @Test
    @DisplayName("La page d'approbation ne nomme pas l'application et ne porte ni méta d'aperçu ni script")
    void approvalPageIsAnonymous() {
        String page = ApprovalPage.forLink(OffsetDateTime.parse("2026-12-08T09:10:00Z"));
        String lower = page.toLowerCase(Locale.ROOT);

        assertThat(List.of("ng portal", "claude", "passerelle", "og:", "<script", "manifest", "favicon"))
                .noneMatch(lower::contains);
        assertThat(page).contains("<form method=\"post\">").contains("Approuver cet appareil")
                .contains("10:10"); // heure de Paris
        assertThat(ApprovalPage.forRecovery()).contains("Code de secours");
    }
}
