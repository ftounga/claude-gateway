package fr.claudegateway.runner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

/** F-308 / SF-308-01 — {@code kill_shell} tue l'arbre de processus, pas seulement le shell. */
@EnabledOnOs({OS.LINUX, OS.MAC})
class BackgroundShellKillTreeTest {

    @Test
    @DisplayName("kill() tue l'arbre : le process parent et son descendant meurent ; idempotent")
    void kill_tue_l_arbre() throws Exception {
        Process p = new ProcessBuilder("bash", "-c", "sleep 300 & wait").start();
        BackgroundShell shell = new BackgroundShell("bash_1", "sleep 300 & wait", p);

        // Le descendant (sleep) doit exister avant le kill — relevé pendant que le parent vit.
        List<ProcessHandle> kids = awaitDescendants(p, Duration.ofSeconds(5));
        assertFalse(kids.isEmpty(), "le descendant sleep devrait exister avant le kill");

        String message = shell.kill();
        assertEquals("Commande bash_1 arrêtée.", message);

        assertTrue(awaitDead(p.toHandle(), Duration.ofSeconds(5)), "le process parent devrait être mort");
        for (ProcessHandle k : kids) {
            assertTrue(awaitDead(k, Duration.ofSeconds(5)),
                    "le descendant (" + k.pid() + ") devrait être mort après kill()");
        }

        // Idempotent : un second kill() redit l'état sans relancer de kill.
        assertEquals("Commande bash_1 arrêtée.", shell.kill());
    }

    @Test
    @DisplayName("kill() d'une tâche déjà terminée ne tue rien et le dit")
    void kill_tache_deja_terminee() throws Exception {
        Process p = new ProcessBuilder("bash", "-c", "true").start();
        BackgroundShell shell = new BackgroundShell("bash_2", "true", p);
        assertTrue(p.waitFor(5, TimeUnit.SECONDS), "la commande true devrait se terminer vite");

        String message = shell.kill();
        assertTrue(message.contains("déjà terminée"), message);
    }

    private static List<ProcessHandle> awaitDescendants(Process p, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        List<ProcessHandle> kids = List.of();
        while (System.nanoTime() < deadline) {
            kids = p.descendants().collect(Collectors.toList());
            if (!kids.isEmpty()) {
                return kids;
            }
            Thread.sleep(50);
        }
        return kids;
    }

    private static boolean awaitDead(ProcessHandle h, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (!h.isAlive()) {
                return true;
            }
            Thread.sleep(50);
        }
        return !h.isAlive();
    }
}
