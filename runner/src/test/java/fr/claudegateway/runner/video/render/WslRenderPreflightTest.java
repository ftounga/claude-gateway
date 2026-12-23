package fr.claudegateway.runner.video.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import fr.claudegateway.runner.OperatingSystem;

/** F-307 / SF-307-01 — préflight WSL du rendu vidéo : détection, classification du navigateur, diagnostic. */
class WslRenderPreflightTest {

    private static final Path WIN_EXE = Path.of("/mnt/c/Program Files/Google/Chrome/Application/chrome.exe");
    private static final Path LINUX_CHROME = Path.of("/usr/bin/chromium");

    private static Function<String, String> env(Map<String, String> values) {
        return values::get;
    }

    /** Un /proc minimal : osrelease et version aux contenus donnés ; le nœud GPU présent si demandé. */
    private static Function<String, String> proc(String osrelease, String version, boolean gpu) {
        return path -> switch (path) {
            case "/proc/sys/kernel/osrelease" -> osrelease;
            case "/proc/version" -> version;
            case "/dev/dri/renderD128" -> gpu ? "present" : null;
            default -> null;
        };
    }

    // ------------------------------------------------------------------ underWsl

    @Test
    @DisplayName("underWsl : vrai si osrelease contient microsoft (WSL2)")
    void wsl_by_osrelease() {
        assertTrue(WslRenderPreflight.underWsl(OperatingSystem.LINUX, env(Map.of()),
                proc("5.15.153.1-microsoft-standard-WSL2", "Linux version 5.15", false)));
    }

    @Test
    @DisplayName("underWsl : vrai via la variable WSL_DISTRO_NAME même si /proc est illisible")
    void wsl_by_env() {
        assertTrue(WslRenderPreflight.underWsl(OperatingSystem.LINUX, env(Map.of("WSL_DISTRO_NAME", "Ubuntu")),
                proc(null, null, false)));
    }

    @Test
    @DisplayName("underWsl : faux sur un Linux natif")
    void not_wsl_on_native_linux() {
        assertFalse(WslRenderPreflight.underWsl(OperatingSystem.LINUX, env(Map.of()),
                proc("6.8.0-45-generic", "Linux version 6.8.0", true)));
    }

    @Test
    @DisplayName("underWsl : faux hors LINUX (Windows natif), même avec une variable WSL parasite")
    void not_wsl_off_linux() {
        assertFalse(WslRenderPreflight.underWsl(OperatingSystem.WINDOWS, env(Map.of("WSL_DISTRO_NAME", "Ubuntu")),
                proc("microsoft", "microsoft", false)));
    }

    // ------------------------------------------------------------------ isWindowsBrowser

    @Test
    @DisplayName("isWindowsBrowser : vrai pour un .exe et pour un chemin sous /mnt")
    void windows_browser_detected() {
        assertTrue(WslRenderPreflight.isWindowsBrowser(WIN_EXE));
        assertTrue(WslRenderPreflight.isWindowsBrowser(Path.of("/mnt/d/Edge/msedge.exe")));
        assertTrue(WslRenderPreflight.isWindowsBrowser(Path.of("/mnt/c")));
    }

    @Test
    @DisplayName("isWindowsBrowser : faux pour un navigateur Linux")
    void linux_browser_not_windows() {
        assertFalse(WslRenderPreflight.isWindowsBrowser(LINUX_CHROME));
        assertFalse(WslRenderPreflight.isWindowsBrowser(Path.of("/opt/google/chrome/chrome")));
        assertFalse(WslRenderPreflight.isWindowsBrowser(null));
    }

    // ------------------------------------------------------------------ diagnostic

    @Test
    @DisplayName("diagnostic : WSL + chrome.exe Windows → RenderFailure nommant WSL, le chemin, Target closed et Linux")
    void diagnostic_fires_under_wsl_with_windows_browser() {
        Optional<RenderFailure> failure = WslRenderPreflight.diagnostic(OperatingSystem.LINUX,
                env(Map.of("WSL_DISTRO_NAME", "Ubuntu")),
                proc("5.15-microsoft-standard-WSL2", "Linux version 5.15", false), WIN_EXE);

        assertTrue(failure.isPresent());
        String message = failure.get().getMessage();
        assertTrue(message.contains("WSL"), "le message doit nommer WSL");
        assertTrue(message.contains("Ubuntu"), "le message doit nommer la distribution");
        assertTrue(message.contains(WIN_EXE.toString()), "le message doit citer le chemin du navigateur Windows");
        assertTrue(message.contains("Target closed"), "le message doit expliquer le symptôme CDP");
        assertTrue(failure.get().remedy().contains("Linux"), "le remède doit viser un navigateur Linux");
    }

    @Test
    @DisplayName("diagnostic : WSL + navigateur Linux → pas de diagnostic (rendu normal)")
    void diagnostic_silent_with_linux_browser_under_wsl() {
        Optional<RenderFailure> failure = WslRenderPreflight.diagnostic(OperatingSystem.LINUX,
                env(Map.of("WSL_DISTRO_NAME", "Ubuntu")),
                proc("5.15-microsoft-standard-WSL2", "Linux version 5.15", false), LINUX_CHROME);

        assertTrue(failure.isEmpty());
    }

    @Test
    @DisplayName("diagnostic : Linux natif + .exe improbable → pas de diagnostic (préflight hors WSL inactif)")
    void diagnostic_silent_on_native_linux() {
        Optional<RenderFailure> failure = WslRenderPreflight.diagnostic(OperatingSystem.LINUX, env(Map.of()),
                proc("6.8.0-45-generic", "Linux version 6.8.0", true), WIN_EXE);

        assertTrue(failure.isEmpty());
    }

    // ------------------------------------------------------------------ noBrowserHint

    @Test
    @DisplayName("noBrowserHint : une ligne WSL (installer un navigateur Linux) sous WSL, vide ailleurs")
    void no_browser_hint() {
        String underWsl = WslRenderPreflight.noBrowserHint(OperatingSystem.LINUX,
                env(Map.of("WSL_DISTRO_NAME", "Ubuntu")), proc("microsoft", "microsoft", false));
        assertTrue(underWsl.contains("WSL") && underWsl.contains("Linux"));

        String native_ = WslRenderPreflight.noBrowserHint(OperatingSystem.LINUX, env(Map.of()),
                proc("6.8.0-generic", "Linux version 6.8", false));
        assertEquals("", native_);
    }
}
