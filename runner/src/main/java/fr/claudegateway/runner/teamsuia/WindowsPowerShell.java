package fr.claudegateway.runner.teamsuia;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Predicate;

import fr.claudegateway.runner.OperatingSystem;

/**
 * Où trouver le <b>Windows PowerShell</b> qui parle à l'accessibilité de Windows (F-283 / SF-283-02).
 *
 * <p>Deux postes réels : le runner lancé sous Windows, et le runner lancé <b>dans WSL</b> sur un poste
 * Windows — le cas du poste EDENRED, où l'essai SF-283-01 est passé par {@code powershell.exe} depuis WSL.
 * {@code pwsh} (PowerShell 7) est volontairement écarté : l'essai a été fait avec Windows PowerShell 5.1,
 * dont l'assemblage {@code UIAutomationClient} est garanti ; un {@code pwsh} Linux n'aurait d'ailleurs pas
 * d'écran Windows à lire.</p>
 *
 * <p>Pur et testable : le système, l'environnement et le prédicat « ce fichier existe » sont fournis.</p>
 */
public final class WindowsPowerShell {

    /** Emplacement standard sous Windows, relatif à {@code %SystemRoot%}. */
    static final String WINDOWS_RELATIVE = "System32\\WindowsPowerShell\\v1.0\\powershell.exe";
    /** Emplacement standard vu de WSL (lecteur C: monté). */
    static final String WSL_DEFAULT = "/mnt/c/Windows/System32/WindowsPowerShell/v1.0/powershell.exe";
    /** Fichier que WSL pose quand l'interopérabilité Windows est active. */
    static final String WSL_INTEROP_MARKER = "/proc/sys/fs/binfmt_misc/WSLInterop";

    private WindowsPowerShell() {
    }

    /** Le PowerShell Windows de ce poste, s'il y en a un. Ne lève jamais. */
    public static Optional<String> locate() {
        return locate(OperatingSystem.current(), System.getenv(), WindowsPowerShell::exists);
    }

    static Optional<String> locate(OperatingSystem os, Map<String, String> env, Predicate<String> exists) {
        try {
            if (os == OperatingSystem.WINDOWS) {
                String root = firstNonBlank(env.get("SystemRoot"), env.get("SYSTEMROOT"), env.get("windir"),
                        "C:\\Windows");
                String candidate = root.endsWith("\\") ? root + WINDOWS_RELATIVE : root + "\\" + WINDOWS_RELATIVE;
                // Un poste Windows a toujours son PowerShell ; s'il manque, « powershell.exe » du PATH tente sa chance.
                return Optional.of(exists.test(candidate) ? candidate : "powershell.exe");
            }
            if (os != OperatingSystem.LINUX || !isWsl(env, exists)) {
                return Optional.empty();
            }
            for (String candidate : wslCandidates(env)) {
                if (exists.test(candidate)) {
                    return Optional.of(candidate);
                }
            }
            return Optional.empty();
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    /** WSL : la distribution le dit dans l'environnement, ou l'interopérabilité a posé son marqueur. */
    static boolean isWsl(Map<String, String> env, Predicate<String> exists) {
        return notBlank(env.get("WSL_DISTRO_NAME")) || notBlank(env.get("WSL_INTEROP"))
                || exists.test(WSL_INTEROP_MARKER);
    }

    private static List<String> wslCandidates(Map<String, String> env) {
        List<String> candidates = new ArrayList<>();
        String path = env.get("PATH");
        if (path != null) {
            for (String dir : path.split(":")) {
                if (dir.toLowerCase(java.util.Locale.ROOT).contains("windowspowershell")) {
                    candidates.add(dir.endsWith("/") ? dir + "powershell.exe" : dir + "/powershell.exe");
                }
            }
        }
        candidates.add(WSL_DEFAULT);
        return candidates;
    }

    private static boolean exists(String path) {
        try {
            return Files.isRegularFile(Path.of(path)) || new File(path).isFile();
        } catch (InvalidPathException | SecurityException e) {
            return false;
        }
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (notBlank(value)) {
                return value;
            }
        }
        return "";
    }
}
