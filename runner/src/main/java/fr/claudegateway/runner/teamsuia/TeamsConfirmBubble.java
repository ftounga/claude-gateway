package fr.claudegateway.runner.teamsuia;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * <b>La bulle « à valider » du raccourci Teams</b> (F-285 / SF-285-03, D5) : après un appui, la gateway a déposé une
 * carte en attente dans le sujet ; le poste affiche une petite fenêtre Windows (WinForms, {@code teams-uia-confirm.ps1})
 * « Teams → sujet · N messages, à valider » avec <b>Valider</b> (Entrée) et <b>Plus tard</b> (Échap). Fermée seule
 * après 60 s : la carte attend alors dans le sujet.
 *
 * <p>Le texte (titre de la conversation, nom du sujet) part au script <b>encodé en Base64</b> : rien de ce texte n'est
 * interprété par PowerShell.</p>
 */
public final class TeamsConfirmBubble {

    /** Ce que rend la bulle. */
    public enum Answer { VALIDATE, LATER, FAILED }

    /** Un peu plus que la minuterie de la bulle (60 s) : au-delà, le processus est tué. */
    static final long TIMEOUT_SECONDS = 75L;

    private final String powershell;
    private final TeamsHotkey.Launcher launcher;

    public TeamsConfirmBubble(String powershell, TeamsHotkey.Launcher launcher) {
        this.powershell = powershell;
        this.launcher = launcher;
    }

    /** La bulle par défaut (vrai processus PowerShell). */
    public static TeamsConfirmBubble of(String powershell) {
        return new TeamsConfirmBubble(powershell,
                command -> new ProcessBuilder(command).redirectErrorStream(false).start());
    }

    /** Le script de la bulle avec son texte, encodé (jamais en clair dans le script). */
    static String script(String text) throws IOException {
        String encoded = Base64.getEncoder().encodeToString((text == null ? "" : text)
                .getBytes(StandardCharsets.UTF_8));
        return TeamsUiaTools.script("teams-uia-confirm.ps1").replace("__TEXT__", encoded);
    }

    /** Affiche la bulle et attend la réponse (au plus {@link #TIMEOUT_SECONDS} s). Ne lève jamais. */
    public Answer ask(String text) {
        if (powershell == null) {
            return Answer.FAILED;
        }
        Process process = null;
        try {
            List<String> command = TeamsUiaTools.commandLine(powershell, script(text));
            process = launcher.start(command);
            Answer answer = Answer.LATER;
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(),
                    StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    answer = answerOf(line);
                    if (answer != null) {
                        break;
                    }
                }
            }
            process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            return answer == null ? Answer.LATER : answer;
        } catch (IOException e) {
            return Answer.FAILED;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Answer.FAILED;
        } finally {
            if (process != null) {
                process.destroy();
            }
        }
    }

    /** Une ligne de la bulle ; {@code null} si elle ne dit rien. */
    static Answer answerOf(String line) {
        String l = line == null ? "" : line.strip();
        if ("VALIDATE".equals(l)) {
            return Answer.VALIDATE;
        }
        if ("LATER".equals(l)) {
            return Answer.LATER;
        }
        if (l.startsWith("CGERR:")) {
            return Answer.FAILED;
        }
        return null;
    }
}
