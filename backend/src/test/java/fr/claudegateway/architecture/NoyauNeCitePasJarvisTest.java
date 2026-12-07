package fr.claudegateway.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

/**
 * F-288 / SF-288-04 — <b>le noyau ne cite pas Jarvis</b>. Jarvis sera extrait dans son propre module Maven
 * ({@code backend-jarvis}, SF-288-05) : le noyau ne peut alors plus le voir, et toute citation empêcherait la
 * compilation. D'ici là, cette garde empêche qu'une nouvelle citation n'apparaisse (un autre chantier peut livrer en
 * parallèle). Le noyau parle à Jarvis par des interfaces qu'il possède ({@code AccountDataPurger},
 * {@code DictationClipUsage}, {@code NamedTurnRefusalException}…), Jarvis les implémente.
 *
 * <p>Seule exception, NOMMÉE et en voie de disparition : {@code atelier/AtelierChatService.java} (SF-288-03).</p>
 */
class NoyauNeCitePasJarvisTest {

    private static final Path MAIN = Path.of("src/main/java/fr/claudegateway");
    private static final Set<String> EXCEPTIONS_EN_COURS = Set.of("atelier/AtelierChatService.java");

    @Test
    void aucunFichierDuNoyauNeCiteJarvis() throws IOException {
        List<String> fautifs;
        try (Stream<Path> files = Files.walk(MAIN)) {
            fautifs = files.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> !MAIN.relativize(p).startsWith("jarvis"))
                    .filter(p -> !EXCEPTIONS_EN_COURS.contains(MAIN.relativize(p).toString().replace('\\', '/')))
                    .filter(NoyauNeCitePasJarvisTest::citeJarvis)
                    .map(p -> MAIN.relativize(p).toString())
                    .sorted()
                    .toList();
        }
        assertThat(fautifs)
                .as("Ces fichiers du noyau citent fr.claudegateway.jarvis : passer par une interface du noyau que "
                        + "Jarvis implémente (cadrage F-288, docs/features/F-288/CADRAGE-F-288-backend-en-modules.md)")
                .isEmpty();
    }

    @Test
    void laGardeVoitUneCitation() {
        assertThat(cite("import fr.claudegateway.jarvis.JarvisUsageService;")).isTrue();
        assertThat(cite("private fr.claudegateway.jarvis.budget.JarvisBudgetService b;")).isTrue();
        assertThat(cite("// fr.claudegateway.jarvisien n'est pas jarvis")).isFalse();
        assertThat(cite("import fr.claudegateway.atelier.veille.JarvisWatchRepository;")).isFalse();
    }

    private static boolean citeJarvis(Path p) {
        try {
            return cite(Files.readString(p, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException(p.toString(), e);
        }
    }

    static boolean cite(String source) {
        return source.matches("(?s).*\\bfr\\.claudegateway\\.jarvis\\b(?!\\w).*");
    }
}
