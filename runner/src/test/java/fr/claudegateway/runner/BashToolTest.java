package fr.claudegateway.runner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Outil {@code bash} du runner (F-38 / SF-38-07) : exécution réelle d'un processus, diffusion de la
 * sortie, code de sortie, confinement du {@code cwd}, bornes et annulation.
 *
 * <p>Les cas qui lancent un vrai processus sont désactivés sous Windows : l'interpréteur y est
 * {@code cmd.exe} et la syntaxe des commandes de test n'y a pas de sens. Les gardes (opt-in,
 * validation d'entrée, confinement) sont vérifiées sur toutes les plateformes.</p>
 */
@DisabledOnOs(OS.WINDOWS)
class BashToolTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * Interpréteur élu pour ces tests (F-38 / SF-38-27). L'outil ne choisit plus lui-même : on lui
     * donne l'élection, et ces cas s'exécutent tous sous un shell POSIX — c'est ce que garantit le
     * {@code @DisabledOnOs(WINDOWS)} de la classe.
     */
    private static final ShellElection POSIX_SHELL =
            ShellElection.elect(OperatingSystem.LINUX, System.getenv(), Files::isExecutable);

    @TempDir
    Path root;

    private RecordingContext context;

    @BeforeEach
    void setUp() {
        context = new RecordingContext();
    }

    @Test
    void executeUneCommandeEtRendSonCodeDeSortie() {
        ToolOutcome outcome = enabled().run(command("echo bonjour"), context);

        assertTrue(outcome.ok(), "Une commande qui tourne est un succès d'appel");
        assertEquals(0, outcome.exitCode());
        assertEquals("", outcome.content(), "La sortie passe par le flux, pas par le contenu");
        assertEquals("bonjour\n", context.text("stdout"));
    }

    @Test
    void diffuseStdoutEtStderrSurUnCompteurPartageEtCroissant() {
        ToolOutcome outcome = enabled().run(command("echo un; echo deux 1>&2; echo trois"), context);

        assertTrue(outcome.ok());
        assertEquals("un\ntrois\n", context.text("stdout"));
        assertEquals("deux\n", context.text("stderr"));
        // Le contexte reçoit les fragments dans l'ordre réel d'émission : c'est ce que le compteur
        // seq partagé du dispatcher transporte ensuite (contrat §2.3).
        assertEquals(3, context.chunks.size());
    }

    @Test
    void unCodeDeSortieNonNulResteUnAppelReussi() {
        ToolOutcome outcome = enabled().run(command("exit 3"), context);

        assertTrue(outcome.ok(), "La commande a tourné : son échec est une information, pas une panne");
        assertEquals(3, outcome.exitCode());
    }

    @Test
    void executeDansLeCwdDemande() throws IOException {
        Files.createDirectories(root.resolve("sous/dossier"));
        Files.writeString(root.resolve("sous/dossier/marqueur.txt"), "x");

        ObjectNode input = command("ls");
        input.put("cwd", "sous/dossier");
        ToolOutcome outcome = enabled().run(input, context);

        assertTrue(outcome.ok());
        assertTrue(context.text("stdout").contains("marqueur.txt"));
    }

    @Test
    void unCwdHorsDeLaRacineNEstRefuseQueSIlNExistePas() {
        // F-73 / SF-73-01 : le cwd n'est plus confiné. Ce qui reste vérifié est son existence —
        // un dossier de départ faux ferait échouer la commande sans dire pourquoi.
        ObjectNode input = command("echo x");
        input.put("cwd", "../ailleurs-qui-n-existe-pas");

        ToolOutcome outcome = enabled().run(input, context);

        assertFalse(outcome.ok());
        assertEquals("not_found", outcome.errorCode());
        assertTrue(context.chunks.isEmpty(), "Rien n'a été exécuté");
    }

    @Test
    void demarreDansUnCwdHorsDeLaRacineQuandIlExiste(@TempDir Path ailleurs) throws IOException {
        Files.writeString(ailleurs.resolve("marqueur-voisin.txt"), "x");
        ObjectNode input = command("ls");
        input.put("cwd", ailleurs.toString());

        ToolOutcome outcome = enabled().run(input, context);

        assertTrue(outcome.ok(), outcome.errorCode());
        assertTrue(context.text("stdout").contains("marqueur-voisin.txt"), context.text("stdout"));
    }

    @Test
    void uneCommandeSortDuDossierDuProjetEtCestDitAinsi() throws IOException {
        // Le test qui aurait dû exister depuis SF-38-07. Le commentaire du code affirmait qu'« une
        // commande ne s'exécute jamais hors de la racine exposée » ; aucun test ne le vérifiait,
        // et c'était faux. Celui-ci fige la vérité du produit (F-73 / SF-73-01).
        Path voisin = Files.createDirectories(root.getParent().resolve("voisin-" + root.getFileName()));
        Files.writeString(voisin.resolve("trouve.txt"), "x");
        try {
            ToolOutcome outcome = enabled().run(
                    command("cd ../" + voisin.getFileName() + " && ls"), context);

            assertTrue(outcome.ok(), outcome.errorCode());
            assertTrue(context.text("stdout").contains("trouve.txt"), context.text("stdout"));
        } finally {
            Files.deleteIfExists(voisin.resolve("trouve.txt"));
            Files.deleteIfExists(voisin);
        }
    }

    @Test
    void refuseUnCwdInexistantOuQuiNestPasUnDossier() throws IOException {
        ObjectNode absent = command("echo x");
        absent.put("cwd", "nulle-part");
        assertEquals("not_found", enabled().run(absent, context).errorCode());

        Files.writeString(root.resolve("fichier.txt"), "x");
        ObjectNode fichier = command("echo x");
        fichier.put("cwd", "fichier.txt");
        assertEquals("not_a_file", enabled().run(fichier, context).errorCode());
    }

    @Test
    void refuseLexecutionQuandLaMachineNeLaPasAutorisee() {
        ToolOutcome outcome = new BashTool(new PathResolver(root), false, POSIX_SHELL).run(command("echo x"), context);

        assertFalse(outcome.ok());
        assertEquals("unsupported_tool", outcome.errorCode());
        assertTrue(context.chunks.isEmpty(), "Aucun processus n'a été lancé");
    }

    // ------------------------------------------------------------ F-284 / SF-284-01 : choix du shell

    @Test
    void sansChampShellLaLigneEstCelleDeLElu() {
        ObjectNode input = command("echo x");
        assertEquals(enabled().shellCommand("echo x"), enabled().shellCommand(input, "echo x"));
        input.put("shell", "  ");
        assertEquals(enabled().shellCommand("echo x"), enabled().shellCommand(input, "echo x"));
    }

    @Test
    void executeSousLeShellPosixDemande() {
        ObjectNode input = command("echo choisi");
        input.put("shell", "posix");
        ToolOutcome outcome = enabled().run(input, context);

        assertTrue(outcome.ok(), String.valueOf(outcome.errorMessage()));
        assertEquals(0, outcome.exitCode());
        assertEquals("choisi\n", context.text("stdout"));
    }

    @Test
    void choisitPowerShellQuandLePosteLeConnait() {
        ShellElection withPwsh = ShellElection.elect(OperatingSystem.LINUX,
                java.util.Map.of("PATH", "/opt/pwsh"), path -> true);
        BashTool tool = new BashTool(new PathResolver(root), true, withPwsh);
        ObjectNode input = command("Get-Date");
        input.put("shell", "pwsh");

        List<String> line = tool.shellCommand(input, "Get-Date");
        assertEquals(java.nio.file.Path.of("/opt/pwsh", "pwsh").toString(), line.get(0));
        assertEquals(List.of("-NoProfile", "-NonInteractive", "-EncodedCommand"), line.subList(1, 4));
    }

    @Test
    void refuseUnShellAbsentDuPosteSansRienLancer() {
        ObjectNode input = command("dir");
        input.put("shell", "cmd");
        ToolOutcome outcome = enabled().run(input, context);

        assertFalse(outcome.ok());
        assertEquals("invalid_input", outcome.errorCode());
        assertTrue(outcome.errorMessage().contains("cmd n'est pas disponible"), outcome.errorMessage());
        assertTrue(context.chunks.isEmpty(), "Aucun processus n'a été lancé");
    }

    @Test
    void refuseUnShellInconnuSansRienLancer() {
        ObjectNode input = command("echo x");
        input.put("shell", "zsh");
        ToolOutcome outcome = enabled().run(input, context);

        assertFalse(outcome.ok());
        assertEquals("invalid_input", outcome.errorCode());
        assertTrue(outcome.errorMessage().contains("Shell inconnu : zsh"), outcome.errorMessage());
        assertTrue(context.chunks.isEmpty(), "Aucun processus n'a été lancé");
    }

    @Test
    void refuseUneCommandeAbsenteVideOuTropLongue() {
        assertEquals("invalid_input", enabled().run(MAPPER.createObjectNode(), context).errorCode());
        assertEquals("invalid_input", enabled().run(command("   "), context).errorCode());
        assertEquals("invalid_input",
                enabled().run(command("x".repeat(BashTool.MAX_COMMAND_CHARS + 1)), context).errorCode());
    }

    @Test
    void tueLeProcessusQuandLeThreadEstInterrompu() throws Exception {
        BashTool tool = enabled();
        CountDownLatch started = new CountDownLatch(1);
        AtomicReference<ToolOutcome> result = new AtomicReference<>();

        Thread worker = new Thread(() -> {
            started.countDown();
            result.set(tool.run(command("sleep 30"), context));
        });
        worker.start();
        assertTrue(started.await(5, TimeUnit.SECONDS));
        Thread.sleep(300); // laisse le processus démarrer
        worker.interrupt();
        worker.join(10_000);

        assertFalse(worker.isAlive(), "L'appel rend la main dès l'interruption : le processus est tué");
        assertNotNull(result.get());
        assertFalse(result.get().ok());
        assertEquals("cancelled", result.get().errorCode());
    }

    @Test
    void coupeUneSortieVolumineuseEtMarqueLaTroncature() {
        // ~1 Mio de sortie : bien au-delà du plafond de diffusion de 256 Kio.
        ToolOutcome outcome = enabled().run(
                command("head -c 1048576 /dev/zero | tr '\\0' 'a'"), context);

        assertTrue(outcome.ok());
        assertTrue(outcome.truncated(), "Le producteur signale qu'il a coupé");
        assertTrue(context.bytes() <= BashTool.MAX_STREAM_BYTES,
                "La sortie diffusée reste sous le plafond : " + context.bytes());
    }

    @Test
    void refuseUneSecondeCommandeSimultaneeQuandLaBorneEstUn() throws Exception {
        BashTool tool = new BashTool(new PathResolver(root), true, POSIX_SHELL, null, 1);
        CountDownLatch started = new CountDownLatch(1);
        Thread first = new Thread(() -> {
            started.countDown();
            tool.run(command("sleep 2"), context);
        });
        first.start();
        assertTrue(started.await(5, TimeUnit.SECONDS));
        Thread.sleep(300);

        ToolOutcome refused = tool.run(command("echo x"), new RecordingContext());

        assertFalse(refused.ok());
        assertEquals("denied", refused.errorCode());
        assertEquals(BashTool.BUSY_MESSAGE, refused.errorMessage());
        first.interrupt();
        first.join(10_000);
    }

    @Test
    void accepteNCommandesSimultaneesPuisRefuseLaSuivante() throws Exception {
        // F-195 / SF-195-02 : borne à 2 — deux commandes tournent ensemble, la 3e reçoit le refus
        // « occupé » inchangé (contrat F-188), et chaque appel garde SA sortie.
        BashTool tool = new BashTool(new PathResolver(root), true, POSIX_SHELL, null, 2);
        RecordingContext firstOut = new RecordingContext();
        RecordingContext secondOut = new RecordingContext();
        CountDownLatch started = new CountDownLatch(2);
        AtomicReference<ToolOutcome> firstResult = new AtomicReference<>();
        AtomicReference<ToolOutcome> secondResult = new AtomicReference<>();
        Thread first = new Thread(() -> {
            started.countDown();
            firstResult.set(tool.run(command("echo premier; sleep 1"), firstOut));
        });
        Thread second = new Thread(() -> {
            started.countDown();
            secondResult.set(tool.run(command("echo second; sleep 1"), secondOut));
        });
        long begin = System.nanoTime();
        first.start();
        second.start();
        assertTrue(started.await(5, TimeUnit.SECONDS));
        Thread.sleep(300);

        ToolOutcome refused = tool.run(command("echo x"), new RecordingContext());
        first.join(10_000);
        second.join(10_000);
        long elapsedMs = (System.nanoTime() - begin) / 1_000_000;

        assertEquals("denied", refused.errorCode());
        assertEquals(BashTool.BUSY_MESSAGE, refused.errorMessage());
        assertTrue(firstResult.get().ok());
        assertTrue(secondResult.get().ok());
        assertTrue(elapsedMs < 1_900, "les deux commandes ont tourné ensemble : " + elapsedMs + " ms");
        assertEquals("premier\n", firstOut.text("stdout"));
        assertEquals("second\n", secondOut.text("stdout"));
    }

    @Test
    void laBorneSeLitDansLEnvironnementEtResteBornee() {
        assertEquals(BashTool.DEFAULT_CONCURRENCY, BashTool.resolveConcurrency(java.util.Map.of()));
        assertEquals(BashTool.DEFAULT_CONCURRENCY, BashTool.resolveConcurrency(null));
        assertEquals(2, BashTool.resolveConcurrency(java.util.Map.of(BashTool.CONCURRENCY_ENV, " 2 ")));
        assertEquals(1, BashTool.resolveConcurrency(java.util.Map.of(BashTool.CONCURRENCY_ENV, "0")));
        assertEquals(BashTool.MAX_CONCURRENCY,
                BashTool.resolveConcurrency(java.util.Map.of(BashTool.CONCURRENCY_ENV, "999")));
        assertEquals(BashTool.DEFAULT_CONCURRENCY,
                BashTool.resolveConcurrency(java.util.Map.of(BashTool.CONCURRENCY_ENV, "beaucoup")));
        assertEquals(4, enabled().concurrency());
        assertEquals(1, new BashTool(new PathResolver(root), true, POSIX_SHELL, null, -3).concurrency());
    }

    @Test
    void leMessageOccupeEstCeluiQueLaGatewayReconnait() {
        // Contrat F-188 / SF-188-02 : la gateway compare CE texte (AtelierChatService.RUNNER_BUSY_MESSAGE).
        assertEquals("Une commande est déjà en cours sur ce runner.", BashTool.BUSY_MESSAGE);
    }

    @Test
    void neBloquePasSurUneCommandeQuiLitLentreeStandard() {
        // stdin est fermé au démarrage : `cat` reçoit EOF au lieu d'attendre indéfiniment.
        ToolOutcome outcome = enabled().run(command("cat"), context);

        assertTrue(outcome.ok());
        assertEquals(0, outcome.exitCode());
    }

    @Test
    void unOutilFichierNeRenvoieAucunCodeDeSortie() throws IOException {
        Files.writeString(root.resolve("a.txt"), "x");
        ToolOutcome outcome = new FileTools(new PathResolver(root)).execute("read_file",
                MAPPER.createObjectNode().put("path", "a.txt"), ToolContext.none());

        assertNull(outcome.exitCode(), "exitCode n'existe que pour bash (contrat §2.4)");
    }

    private BashTool enabled() {
        return new BashTool(new PathResolver(root), true, POSIX_SHELL);
    }

    private static ObjectNode command(String command) {
        return MAPPER.createObjectNode().put("command", command);
    }

    /** Contexte de test : mémorise les fragments diffusés, dans l'ordre. */
    private static final class RecordingContext implements ToolContext {
        private final List<String[]> chunks = new ArrayList<>();

        @Override
        public synchronized void stream(String stream, String chunk) {
            chunks.add(new String[] { stream, chunk });
        }

        @Override
        public long timeoutMs() {
            return 30_000L;
        }

        @Override
        public boolean cancelled() {
            return false;
        }

        synchronized String text(String stream) {
            StringBuilder builder = new StringBuilder();
            chunks.stream().filter(c -> c[0].equals(stream)).forEach(c -> builder.append(c[1]));
            return builder.toString();
        }

        synchronized long bytes() {
            return chunks.stream().mapToLong(c -> c[1].getBytes(java.nio.charset.StandardCharsets.UTF_8).length).sum();
        }
    }
}
