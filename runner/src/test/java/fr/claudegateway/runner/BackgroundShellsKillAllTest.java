package fr.claudegateway.runner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

/** F-308 / SF-308-04 — « tout arrêter » : {@code killAll()} arrête toutes les tâches de fond, enfants compris. */
@EnabledOnOs({OS.LINUX, OS.MAC})
class BackgroundShellsKillAllTest {

    @Test
    @DisplayName("killAll() arrête toutes les tâches en cours (arbre compris) et les confirme ; idempotent")
    void killAll_arrete_tout() throws Exception {
        BackgroundShells registry = new BackgroundShells();
        List<Process> processes = new ArrayList<>();
        List<ProcessHandle> enfants = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            Process p = new ProcessBuilder("bash", "-c", "sleep 300 & wait").start();
            processes.add(p);
            Optional<String> id = registry.register("sleep 300 & wait", p);
            assertTrue(id.isPresent(), "la commande de fond devrait s'enregistrer");
            enfants.addAll(awaitDescendants(p, Duration.ofSeconds(5)));
        }
        assertEquals(2, enfants.size(), "chaque bash devrait avoir lancé un enfant sleep");

        String recap = registry.killAll();
        assertTrue(recap.startsWith("Arrêté 2 tâches de fond"), recap);
        assertTrue(recap.contains("bash_1") && recap.contains("bash_2"), recap);

        for (Process p : processes) {
            assertTrue(awaitDead(p.toHandle(), Duration.ofSeconds(5)), "le parent devrait être mort");
        }
        for (ProcessHandle k : enfants) {
            assertTrue(awaitDead(k, Duration.ofSeconds(5)), "l'enfant " + k.pid() + " devrait être mort");
        }

        // Idempotent : plus rien en cours.
        assertEquals("Aucune tâche de fond en cours à arrêter.", registry.killAll());
    }

    @Test
    @DisplayName("killAll() sans aucune tâche le dit, sans erreur")
    void killAll_sans_tache() {
        assertEquals("Aucune tâche de fond en cours à arrêter.", new BackgroundShells().killAll());
    }

    private static List<ProcessHandle> awaitDescendants(Process p, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            List<ProcessHandle> kids = p.descendants().toList();
            if (!kids.isEmpty()) {
                return kids;
            }
            Thread.sleep(50);
        }
        return List.of();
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
