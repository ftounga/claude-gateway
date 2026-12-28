package fr.claudegateway.atelier.factcheck;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import fr.claudegateway.atelier.factcheck.MessageFacts.Fact;
import fr.claudegateway.atelier.factcheck.MessageFacts.Kind;
import fr.claudegateway.atelier.factcheck.MessageFacts.Source;
import fr.claudegateway.atelier.factcheck.MessageFacts.Verdict;

/** F-304 / SF-304-01 — extraction des faits vivants d'un message et leur lecture dans les sources. */
class MessageFactsTest {

    private static final Instant AT = Instant.parse("2026-12-18T09:32:00Z");

    private static List<String> keys(List<Fact> facts, Kind kind) {
        return facts.stream().filter(f -> f.kind() == kind).map(Fact::key).toList();
    }

    private static Source tool(String text) {
        return new Source(text, "lu par bash", AT);
    }

    private static String message(String body) {
        return "Voici le message :\n\n```message\nÀ : Ingénieur réseau\n" + body + "\n```\n";
    }

    @Test
    @DisplayName("SF-312-03 : une durée n'est pas un compte (« sur 7 jours », « 7 days »)")
    void durationsAreNotCounts() {
        assertThat(MessageFacts.factsOf("0 requête sur 7 jours, 0 requests in 7 days")).isEmpty();
        assertThat(MessageFacts.factsOf("5 sites sur 7")).isNotEmpty();
    }

    @Test
    @DisplayName("extraction : heures, dates, clés, nombres, états")
    void extractsEachKind() {
        List<Fact> facts = MessageFacts.factsOf("La bascule NEM-123 est prévue le 18/12 à 14h, puis 9h05 et 16:30:00. "
                + "68 sur 76 tickets en Backlog, 12 % restants. Le port est ouvert, rotation faite, pas de date.");
        assertThat(keys(facts, Kind.TICKET)).containsExactly("NEM-123");
        assertThat(keys(facts, Kind.DATE)).containsExactly("18/12");
        assertThat(keys(facts, Kind.HEURE)).containsExactly("14:00", "09:05", "16:30");
        assertThat(keys(facts, Kind.NOMBRE)).containsExactly("68", "76", "12");
        assertThat(keys(facts, Kind.ETAT)).contains("ouvert", "c'est fait", "pas de date");
    }

    @Test
    @DisplayName("exclusions : années, URL, normes, nombre à un chiffre, chiffres d'une clé")
    void excludesNoise() {
        List<Fact> facts = MessageFacts.factsOf(
                "En 2026, voir https://jira.example.com/browse/ABC-99?x=1234 ; encodage UTF-8, SHA-256. 3 actions.");
        assertThat(facts).isEmpty();
    }

    @Test
    @DisplayName("date ISO reconnue comme JJ/MM")
    void isoDate() {
        assertThat(keys(MessageFacts.factsOf("le 2026-12-18"), Kind.DATE)).containsExactly("18/12");
    }

    @Test
    @DisplayName("aucun bloc message ⇒ verdict vide")
    void noBlockNoVerdict() {
        assertThat(MessageFacts.check("La bascule est à 14:00.", List.of(), 1)).isEqualTo(Verdict.EMPTY);
    }

    @Test
    @DisplayName("une heure sans source est non relue ; relue sous sa forme Paris, 14h ou UTC")
    void hourRead() {
        String reply = message("La bascule est à 14:00.");
        Verdict none = MessageFacts.check(reply, List.of(), 1);
        assertThat(none.hasIssues()).isTrue();
        assertThat(none.blocks().get(0).unverified()).extracting(Fact::text).containsExactly("14:00");

        assertThat(MessageFacts.check(reply, List.of(tool("start: 14h")), 1).hasIssues()).isFalse();
        assertThat(MessageFacts.check(reply, List.of(tool("\"start\":\"2026-12-18T13:00:00Z\"")), 1).hasIssues())
                .isFalse();
        assertThat(MessageFacts.check(reply, List.of(tool("start 15:00")), 1).hasIssues()).isTrue();
    }

    @Test
    @DisplayName("un nombre se relit comme mot entier : « 168 » ne relit pas « 68 »")
    void numberWholeWord() {
        String reply = message("68 tickets restent en Backlog.");
        assertThat(MessageFacts.check(reply, List.of(tool("total 168")), 1).hasIssues()).isTrue();
        assertThat(MessageFacts.check(reply, List.of(tool("total: 68")), 1).hasIssues()).isFalse();
    }

    @Test
    @DisplayName("« 7 sites » est un fait ; phase, durée, plan du message et mots-outils n'en sont pas")
    void singleDigitCount() {
        assertThat(keys(MessageFacts.factsOf("Il reste 7 sites et 3 nouveaux serveurs, 4 VM."), Kind.NOMBRE))
                .containsExactly("7 site", "3 serveur", "4 vm");
        assertThat(keys(MessageFacts.factsOf("7 sites sur 9 sont prêts."), Kind.NOMBRE))
                .containsExactlyInAnyOrder("7 site", "9 site");
        assertThat(MessageFacts.factsOf("Phase 2 close dans 5 minutes, 3 points à voir, version 7 puis 8 dans l'ordre, "
                + "le 4 mars.")).isEmpty();
    }

    @Test
    @DisplayName("un « 7 » isolé ne relit pas « 7 sites » ; un vrai comptage, si")
    void singleDigitReading() {
        String reply = message("Il reste 7 sites à migrer.");
        for (String noise : List.of("port 7 up", "7. Paris", "id=7", "7 erreurs", "17 sites", "1.7 sites", "exit 7",
                "2026-12-07", "\"rank\": 7")) {
            assertThat(MessageFacts.check(reply, List.of(tool(noise)), 1).hasIssues()).as(noise).isTrue();
        }
        for (String proof : List.of("7 sites", "les sept sites", "7 nouveaux sites", "sites: 7", "| Sites | 7 |",
                "{\"total\": 7}", "Exit code 0\n7\n", "      7 /tmp/sites.txt\n", "7 sur 9 migrés")) {
            assertThat(MessageFacts.check(reply, List.of(tool(proof)), 1).hasIssues()).as(proof).isFalse();
        }
    }

    @Test
    @DisplayName("« 5 % » et « 3 sur 4 » ne se relisent pas sur un chiffre isolé")
    void singleDigitPercentAndRatio() {
        assertThat(MessageFacts.check(message("5 % restants."), List.of(tool("port 5")), 1).hasIssues()).isTrue();
        assertThat(MessageFacts.check(message("5 % restants."), List.of(tool("5.0%")), 1).hasIssues()).isFalse();
        assertThat(MessageFacts.check(message("3 sur 4 faits."), List.of(tool("a 3 b 4")), 1).unverifiedCount())
                .isGreaterThanOrEqualTo(2);
    }

    @Test
    @DisplayName("clé de ticket relue, casse ignorée ; l'état d'un ticket relu est prouvé par sa lecture")
    void ticketAndState() {
        String reply = message("Le ticket NEM-12 est terminé.");
        Verdict none = MessageFacts.check(reply, List.of(), 1);
        assertThat(none.blocks().get(0).unverified()).extracting(Fact::kind)
                .containsExactlyInAnyOrder(Kind.TICKET, Kind.ETAT);

        Verdict read = MessageFacts.check(reply, List.of(tool("{\"key\":\"nem-12\",\"status\":\"Review\"}")), 1);
        assertThat(read.hasIssues()).isFalse();
        assertThat(read.blocks().get(0).verified()).extracting(MessageFacts.Checked::source)
                .containsOnly("lu par bash");
    }

    @Test
    @DisplayName("un état sans ticket se relit en français ou en anglais")
    void stateEnglish() {
        String reply = message("Le port 8443 est ouvert.");
        assertThat(MessageFacts.check(reply, List.of(tool("8443/tcp open https")), 1).hasIssues()).isFalse();
        assertThat(MessageFacts.check(reply, List.of(tool("8443 filtered")), 1).blocks().get(0).unverified())
                .extracting(Fact::text).containsExactly("ouvert");
    }

    @Test
    @DisplayName("une parole de l'utilisateur prouve le fait, « dit par vous »")
    void userSaid() {
        Verdict v = MessageFacts.check(message("Rendez-vous à 10:00."),
                List.of(new Source("on se voit à 10h", "dit par vous", AT)), 1);
        assertThat(v.hasIssues()).isFalse();
        assertThat(v.blocks().get(0).verified().get(0).source()).isEqualTo("dit par vous");
    }

    @Test
    @DisplayName("relance et bandeau nomment le bloc et les faits ; bandeau vide sans écart")
    void texts() {
        Verdict v = MessageFacts.check(message("La bascule est à 14:00."), List.of(), 1);
        assertThat(MessageFacts.relaunchMessage(v)).startsWith("[Contrôle des faits de la gateway]")
                .contains("message n° 1 à Ingénieur réseau : heure « 14:00 »");
        assertThat(MessageFacts.banner(v)).contains("**Non vérifié — contrôle des faits**").contains("« 14:00 »");
        assertThat(MessageFacts.banner(Verdict.EMPTY)).isEmpty();
        assertThat(MessageFacts.logLine(v, true)).isEqualTo(
                "Contrôle des faits : 1 bloc(s), 1 fait(s) non relu(s), 0 doublon(s), "
                        + "0 relance(s) sans réponse vérifiée, 0 constat(s) à confirmer, relance=oui");
    }

    @Test
    @DisplayName("relevé : factCheck ajouté au JSON existant, absent sans bloc")
    void attach() {
        Verdict v = MessageFacts.check(message("68 tickets à 14:00."), List.of(tool("68")), 1);
        String json = MessageFacts.attachTo("{\"inputTokens\":3}", v);
        assertThat(json).contains("\"inputTokens\":3").contains("\"factCheck\"").contains("\"unverified\":[{\"kind\":\"HEURE\"")
                .contains("\"source\":\"lu par bash\"").contains("\"atLabel\":\"18/12 10:32\"");
        assertThat(MessageFacts.attachTo("{\"a\":1}", Verdict.EMPTY)).isEqualTo("{\"a\":1}");
    }

    @Test
    @DisplayName("bornes : 12 faits par bloc")
    void bounded() {
        StringBuilder many = new StringBuilder();
        for (int i = 10; i < 40; i++) {
            many.append(i).append(" ; ");
        }
        assertThat(MessageFacts.factsOf(many.toString())).hasSize(MessageFacts.MAX_FACTS_PER_BLOCK);
    }
}
