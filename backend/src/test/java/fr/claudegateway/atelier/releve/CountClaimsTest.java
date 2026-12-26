package fr.claudegateway.atelier.releve;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** F-314 / SF-314-01 — les comptes d'un message : les choses comptées, pas tous les nombres. */
class CountClaimsTest {

    private static String claims(String text) {
        return String.join("|", CountClaims.of(text).stream().map(c -> c.value() + " " + c.noun()).toList());
    }

    @Test
    void countsOfThings() {
        assertThat(claims("Il reste 11 sites de prod à fermer.")).isEqualTo("11 site");
        assertThat(claims("**75 candidats**, dont 64 dates dépassées")).isEqualTo("75 candidat|64 date");
        assertThat(claims("7 nouveaux sites et 40 LB")).isEqualTo("7 site|40 lb");
        assertThat(claims("1 234 lignes")).isEqualTo("1234 ligne");
        assertThat(claims("All 37 LBs are done")).isEqualTo("37 lb");
    }

    @Test
    void partAndTotalAreTwoCounts() {
        assertThat(claims("58 des 66 constats sont ouverts")).isEqualTo("58 constat|66 constat");
        assertThat(claims("68 sur 76 tickets")).isEqualTo("68 ticket|76 ticket");
        assertThat(claims("6 sites encore ouverts sur 9.")).isEqualTo("6 site|9 site");
        assertThat(claims("31 types de violation désactivés sur 10 LB")).isEqualTo("31 type|10 lb");
        assertThat(CountClaims.of("6 sites sur 9")).extracting(CountClaims.Claim::subset).containsExactly(true, false);
    }

    @Test
    void whatIsNotACount() {
        for (String text : new String[] {"dans 15 minutes", "depuis 3 semaines", "le 22/12 à 14:00", "le port 443 est ouvert",
                "sur 10.0.12.5 seulement", "erreur 403 hors Zscaler", "TLS 1.2", "12 %", "en 2026 nous", "EC-5589 clos",
                "les 37 autres à jour", "53 millions d'adresses", "https://exemple.fr/12/sites", "le 12 est férié", "1 site", "Rule 621 sources", "3 points à voir"}) {
            assertThat(claims(text)).as(text).isEmpty();
        }
    }
}
