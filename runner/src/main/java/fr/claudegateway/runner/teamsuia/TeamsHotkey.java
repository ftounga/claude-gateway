package fr.claudegateway.runner.teamsuia;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.Consumer;

/**
 * <b>Le raccourci clavier global du poste</b> (F-283 / SF-283-04) : un petit processus Windows PowerShell
 * ({@code teams-uia-hotkey.ps1}) lancé et <b>supervisé</b> par le runner — y compris quand le runner tourne dans
 * WSL, où Java ne peut pas écouter le clavier de Windows. Le processus n'écoute que la combinaison demandée
 * ({@code RegisterHotKey}) et écrit « HOTKEY » à chaque appui ; le runner prévient alors la gateway, qui fait la
 * même chose que le bouton « Teams » vers le sujet choisi.
 *
 * <p>Désactivé par défaut. Un seul par runner (les deux transports partagent l'instance). Relancé s'il meurt
 * (5 s, 30 s, 60 s), abandonné après 5 échecs d'affilée ou si la combinaison est prise par une autre
 * application. Arrêté avec le runner.</p>
 */
public final class TeamsHotkey {

    /** Lanceur de processus (simulé dans les tests). */
    @FunctionalInterface
    public interface Launcher {
        Process start(List<String> command) throws IOException;
    }

    static final long[] BACKOFF_MS = { 5_000L, 30_000L, 60_000L };
    static final int MAX_FAILURES = 5;
    /** Deux appuis à moins de 2 s n'en font qu'un : une lecture Teams prend déjà ~3 s. */
    static final long DEBOUNCE_MS = 2_000L;

    private static volatile TeamsHotkey shared;

    private final String powershell;
    private final Launcher launcher;
    private final Consumer<String> log;
    private volatile Runnable onPress = () -> { };

    private Thread supervisor;
    private Process process;
    private String activeCombo;
    private volatile String state = "désactivé";
    private volatile long lastPress;

    public TeamsHotkey(String powershell, Launcher launcher, Consumer<String> log) {
        this.powershell = powershell;
        this.launcher = launcher;
        this.log = log == null ? s -> { } : log;
    }

    /** L'instance du runner (créée au premier appel). */
    public static TeamsHotkey shared(String powershell, Consumer<String> log) {
        TeamsHotkey current = shared;
        if (current == null) {
            synchronized (TeamsHotkey.class) {
                current = shared;
                if (current == null) {
                    current = new TeamsHotkey(powershell,
                            command -> new ProcessBuilder(command).redirectErrorStream(false).start(), log);
                    shared = current;
                    Runtime.getRuntime().addShutdownHook(new Thread(shared::stop, "teams-hotkey-stop"));
                }
            }
        }
        return current;
    }

    /** Le PowerShell Windows du poste ({@code null} hors Windows) — F-285 / SF-285-03 : la bulle « à valider ». */
    public String powershell() {
        return powershell;
    }

    /** Ce que fait un appui (prévenir la gateway). */
    public void onPress(Runnable action) {
        this.onPress = action == null ? () -> { } : action;
    }

    /** État lisible (« actif : Ctrl+Alt+T », « désactivé », « combinaison prise »…). */
    public String state() {
        return state;
    }

    /**
     * Applique le réglage venu de la gateway.
     *
     * @return message d'erreur, ou {@code null} si le réglage est appliqué
     */
    public synchronized String apply(boolean enabled, String combo) {
        if (!enabled) {
            stop();
            state = "désactivé";
            return null;
        }
        if (powershell == null) {
            return "Ce poste n'est pas sous Windows : pas de raccourci clavier.";
        }
        HotkeyCombo parsed = HotkeyCombo.parse(combo == null || combo.isBlank() ? HotkeyCombo.DEFAULT : combo)
                .orElse(null);
        if (parsed == null) {
            return "Combinaison non comprise : " + combo + " (ex. Ctrl+Alt+T).";
        }
        if (parsed.label().equals(activeCombo) && supervisor != null && supervisor.isAlive()) {
            return null;
        }
        stop();
        activeCombo = parsed.label();
        state = "démarrage : " + parsed.label();
        String script;
        try {
            script = TeamsUiaTools.script("teams-uia-hotkey.ps1")
                    .replace("__MODIFIERS__", Integer.toString(parsed.modifiers()))
                    .replace("__KEY__", Integer.toString(parsed.key()));
        } catch (IOException e) {
            return "Script du raccourci introuvable dans ce runner.";
        }
        List<String> command = TeamsUiaTools.commandLine(powershell, script);
        Thread thread = new Thread(() -> supervise(command, parsed.label()), "teams-hotkey");
        thread.setDaemon(true);
        supervisor = thread;
        thread.start();
        return null;
    }

    /** Arrête le processus et sa supervision. */
    public synchronized void stop() {
        Thread thread = supervisor;
        supervisor = null;
        activeCombo = null;
        if (thread != null) {
            thread.interrupt();
        }
        Process p = process;
        process = null;
        if (p != null) {
            try {
                p.descendants().forEach(ProcessHandle::destroy);
            } catch (UnsupportedOperationException e) {
                // processus sans poignée système (simulé) : le destroy suffit
            }
            p.destroy();
        }
    }

    private void supervise(List<String> command, String label) {
        int failures = 0;
        while (!Thread.currentThread().isInterrupted()) {
            String verdict = runOnce(command, label);
            if (Thread.currentThread().isInterrupted() || "stopped".equals(verdict)) {
                return;
            }
            if (verdict != null && verdict.startsWith("hotkey_taken")) {
                state = "combinaison prise par une autre application : " + label;
                log.accept("Raccourci Teams : " + label + " est déjà pris par une autre application.");
                return;
            }
            failures++;
            if (failures >= MAX_FAILURES) {
                state = "arrêté après " + failures + " échecs";
                log.accept("Raccourci Teams : arrêté après " + failures + " échecs (" + verdict + ").");
                return;
            }
            state = "relance…";
            try {
                Thread.sleep(BACKOFF_MS[Math.min(failures - 1, BACKOFF_MS.length - 1)]);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    /** Un passage du processus ; rend la cause de sa fin. */
    String runOnce(List<String> command, String label) {
        Process p;
        try {
            p = launcher.start(command);
        } catch (IOException e) {
            return "lancement impossible";
        }
        synchronized (this) {
            if (Thread.currentThread().isInterrupted()) {
                p.destroy();
                return "stopped";
            }
            process = p;
        }
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(p.getInputStream(),
                StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String l = line.strip();
                if ("READY".equals(l)) {
                    state = "actif : " + label;
                    log.accept("Raccourci Teams actif : " + label + " envoie la conversation ouverte au sujet choisi.");
                } else if ("HOTKEY".equals(l)) {
                    press();
                } else if (l.startsWith("CGERR:")) {
                    return l.substring("CGERR:".length());
                }
            }
        } catch (IOException e) {
            // flux coupé : la fin du processus fait foi
        } finally {
            p.destroy();
        }
        return Thread.currentThread().isInterrupted() ? "stopped" : "processus terminé";
    }

    void press() {
        long now = System.currentTimeMillis();
        if (now - lastPress < DEBOUNCE_MS) {
            return;
        }
        lastPress = now;
        Thread worker = new Thread(() -> {
            try {
                onPress.run();
            } catch (RuntimeException e) {
                log.accept("Raccourci Teams : envoi impossible (" + e.getMessage() + ").");
            }
        }, "teams-hotkey-press");
        worker.setDaemon(true);
        worker.start();
    }
}
