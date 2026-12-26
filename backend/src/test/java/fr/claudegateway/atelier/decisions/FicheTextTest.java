package fr.claudegateway.atelier.decisions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import fr.claudegateway.runner.exec.RunnerToolGateway.Insertion;

/** F-311 / SF-311-03 — compléter une fiche sans toucher à un seul octet d'origine. */
class FicheTextTest {

    private static final String MARK = "(corrigé)";

    private static String complete(String text, List<String> added, Integer... stale) {
        FicheText f = FicheText.of(text.getBytes(StandardCharsets.UTF_8));
        return f.after(f.insertions(added, List.of(stale), MARK));
    }

    @Test
    @DisplayName("section créée avant la deuxième section : le statut reste en tête")
    void createsSectionAfterStatus() {
        assertThat(complete("# T\n\n## Statut\nok\n\n## Suite\nx\n", List.of("- b", "- a"))).isEqualTo(
                "# T\n\n## Statut\nok\n\n## Décisions notées automatiquement\n\n- b\n- a\n\n## Suite\nx\n");
    }

    @Test
    @DisplayName("section existante : la note la plus récente passe en tête")
    void reusesSection() {
        String once = complete("## Statut\nok\n\n## Suite\nx\n", List.of("- a"));
        assertThat(complete(once, List.of("- b")))
                .contains("## Décisions notées automatiquement\n\n- b\n- a\n\n## Suite")
                .containsOnlyOnce("## Décisions");
    }

    @Test
    @DisplayName("fichier sans deuxième section, ou sans fin de ligne : section à la fin")
    void appends() {
        assertThat(complete("## Statut\nok", List.of("- a")))
                .isEqualTo("## Statut\nok\n\n## Décisions notées automatiquement\n\n- a\n");
        assertThat(complete("", List.of("- a"))).isEqualTo("## Décisions notées automatiquement\n\n- a\n");
    }

    @Test
    @DisplayName("un titre dans un bloc de code n'est pas une section")
    void ignoresCode() {
        assertThat(complete("## A\n```\n## B\n## C\n```\nfin\n", List.of("- a")))
                .startsWith("## A\n```\n## B\n## C\n```\nfin\n\n## Décisions");
    }

    @Test
    @DisplayName("la ligne contredite est marquée, dans la dernière cellule d'un tableau, jamais dans un titre ou du code")
    void marksStaleLines() {
        String text = "# Titre\n- vieux\n| a | Partiel |\n|---|---|\n```\ncode\n```\n";
        assertThat(complete(text, List.of(), 0, 1, 2, 3, 5))
                .isEqualTo("# Titre\n- vieux (corrigé)\n| a | Partiel  (corrigé)|\n|---|---|\n```\ncode\n```\n");
        String marked = "- vieux (corrigé le 01/01/2026, voir « Décisions notées automatiquement »)\n";
        assertThat(complete(marked, List.of(), 0)).isEqualTo(marked);
    }

    @Test
    @DisplayName("CRLF, BOM et Windows-1252 conservés")
    void keepsEncoding() {
        byte[] crlf = "\uFEFF## A\r\né\r\n## B\r\n".getBytes(StandardCharsets.UTF_8);
        assertThat(apply(crlf, "- é")).isEqualTo(
                "\uFEFF## A\r\né\r\n## Décisions notées automatiquement\r\n\r\n- é\r\n\r\n## B\r\n"
                        .getBytes(StandardCharsets.UTF_8));
        Charset ansi = Charset.forName("windows-1252");
        assertThat(apply("## A\né\n".getBytes(ansi), "- « é »"))
                .isEqualTo("## A\né\n\n## Décisions notées automatiquement\n\n- « é »\n".getBytes(ansi));
    }

    @Test
    @DisplayName("Windows-1252 : les signes absents du jeu sont écrits autrement, et relus à l'identique")
    void writable() {
        FicheText ansi = FicheText.of("é\n".getBytes(Charset.forName("windows-1252")));
        String line = ansi.writable("- 10 → 20 ≥ 5");
        assertThat(line).isEqualTo("- 10 -> 20 >= 5");
        assertThat(ansi.after(ansi.insertions(List.of(line), List.of(), MARK))).contains(line);
        assertThat(FicheText.of("é\n".getBytes(StandardCharsets.UTF_8)).writable("→")).isEqualTo("→");
    }

    @Test
    @DisplayName("UTF-16 ou binaire : refusé")
    void refusesUtf16() {
        assertThatThrownBy(() -> FicheText.of("## A".getBytes(StandardCharsets.UTF_16)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static byte[] apply(byte[] before, String line) {
        FicheText f = FicheText.of(before);
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        int done = 0;
        for (Insertion i : f.insertions(List.of(line), List.of(), MARK)) {
            out.write(before, done, i.at() - done);
            out.writeBytes(i.bytes());
            done = i.at();
        }
        out.write(before, done, before.length - done);
        return out.toByteArray();
    }
}
