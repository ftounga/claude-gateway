package fr.claudegateway.runner.video.render;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;

import fr.claudegateway.runner.OperatingSystem;

/**
 * <b>Préflight WSL du rendu vidéo</b> (F-307 / SF-307-01).
 *
 * <p>Sur un poste Windows + WSL, {@link ChromePaths} peut résoudre un {@code chrome.exe} <i>Windows</i>
 * (candidat sous {@code /mnt/c}, ou surcharge {@code CLAUDE_TEAMS_CHROME_PATH} vers un {@code .exe}).
 * Ce navigateur <b>ne se pilote pas depuis WSL</b> : son DevTools/CDP ouvre un port côté Windows que le
 * process Linux ne joint pas, et HyperFrames meurt sur « {@code Target.setDiscoverTargets: Target closed} ».
 * Le symptôme n'apparaissait qu'au moment du rendu, après la voix off payante.</p>
 *
 * <p>Cette classe décide, <b>avant</b> tout pilotage (donc dès {@code video_render_check}), si l'on est dans
 * ce cas, et prépare le diagnostic complet et actionnable. Logique <b>pure</b> : la lecture de {@code /proc}
 * et de l'environnement est injectée, pour des tests sans poste WSL.</p>
 *
 * <p>Depuis SF-307-02, ce n'est plus un refus sous Linux x64 : {@link RenderToolchain} s'en sert pour écarter le
 * navigateur Windows et prend celui du portail. Le diagnostic ne sort que là où le portail n'en a pas (arm64).</p>
 */
public final class WslRenderPreflight {

    private WslRenderPreflight() {
    }

    /**
     * Tourne-t-on <b>dans</b> WSL ? Vrai seulement sous {@link OperatingSystem#LINUX}, si l'un au moins :
     * <ul>
     *   <li>{@code /proc/sys/kernel/osrelease} ou {@code /proc/version} contient {@code microsoft} ou {@code wsl} ;</li>
     *   <li>{@code WSL_DISTRO_NAME} ou {@code WSL_INTEROP} est non vide.</li>
     * </ul>
     *
     * @param os         système courant
     * @param env        lecture d'environnement (injectée)
     * @param procReader contenu d'un pseudo-fichier {@code /proc} par son chemin, ou {@code null} si illisible (injecté)
     */
    public static boolean underWsl(OperatingSystem os, Function<String, String> env,
            Function<String, String> procReader) {
        if (os != OperatingSystem.LINUX) {
            return false;
        }
        if (notBlank(read(env, "WSL_DISTRO_NAME")) || notBlank(read(env, "WSL_INTEROP"))) {
            return true;
        }
        return mentionsWsl(read(procReader, "/proc/sys/kernel/osrelease"))
                || mentionsWsl(read(procReader, "/proc/version"));
    }

    /**
     * Le chemin désigne-t-il un navigateur <b>Windows</b> (donc impilotable depuis WSL) ? Vrai si le chemin
     * se termine par {@code .exe} (casse ignorée) ou commence par un point de montage {@code /mnt/<lettre>/}.
     */
    public static boolean isWindowsBrowser(Path browser) {
        if (browser == null) {
            return false;
        }
        String path = browser.toString();
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".exe")) {
            return true;
        }
        // /mnt/c/..., /mnt/d/... : un lecteur Windows monté dans WSL.
        return lower.matches("/mnt/[a-z](/.*)?");
    }

    /**
     * Le distro WSL, s'il est connu par l'environnement (pour un message plus parlant).
     */
    public static Optional<String> distro(Function<String, String> env) {
        String name = read(env, "WSL_DISTRO_NAME");
        return notBlank(name) ? Optional.of(name.strip()) : Optional.empty();
    }

    /**
     * Le diagnostic à lever quand on est sous WSL et que le navigateur <b>résolu</b> est un exécutable Windows.
     *
     * @param os         système courant
     * @param env        lecture d'environnement (injectée)
     * @param procReader lecture de {@code /proc} (injectée)
     * @param browser    le navigateur résolu par {@link ChromePaths}
     * @return le {@link RenderFailure} à lever, ou {@link Optional#empty()} si le cas ne s'applique pas
     */
    public static Optional<RenderFailure> diagnostic(OperatingSystem os,
            Function<String, String> env, Function<String, String> procReader, Path browser) {
        if (browser == null || !underWsl(os, env, procReader) || !isWindowsBrowser(browser)) {
            return Optional.empty();
        }
        String distro = distro(env).map(d -> " (distribution « " + d + " »)").orElse("");
        boolean gpu = "present".equals(renderNode(procReader));
        String gpuLine = gpu
                ? "Pour information : /dev/dri/renderD128 est présent (non requis — HyperFrames rend sans GPU)."
                : "Pour information : pas de /dev/dri/renderD128 (sans effet — HyperFrames rend sans GPU).";
        String problem = "Rendu vidéo sous WSL" + distro + " : le navigateur résolu (" + browser + ") est un "
                + "exécutable Windows, qui ne se pilote pas depuis WSL. Son DevTools (CDP) ouvre un port côté "
                + "Windows que ce process Linux ne joint pas : HyperFrames échouerait sur « Target closed ». "
                + "Je m'arrête ici, avant la voix off, plutôt que de le découvrir au rendu. " + gpuLine;
        String remedy = "Installez un navigateur Chromium **Linux** dans votre distribution WSL "
                + "(par ex. `sudo apt install chromium` ou le paquet google-chrome), puis relancez video_render. "
                + "Si CLAUDE_TEAMS_CHROME_PATH pointe vers le chrome.exe Windows, retirez-la d'abord : elle force "
                + "le navigateur Windows.";
        return Optional.of(new RenderFailure(problem, remedy));
    }

    /**
     * Ligne WSL à ajouter au diagnostic « aucun navigateur trouvé » quand on est sous WSL (installer un
     * navigateur <b>Linux</b>, pas Windows). Vide hors WSL.
     */
    public static String noBrowserHint(OperatingSystem os, Function<String, String> env,
            Function<String, String> procReader) {
        if (!underWsl(os, env, procReader)) {
            return "";
        }
        return " Vous êtes sous WSL : installez un navigateur Chromium **Linux** dans la distribution "
                + "(`sudo apt install chromium` ou le paquet google-chrome) — un chrome.exe Windows ne se pilote "
                + "pas depuis WSL.";
    }

    private static String renderNode(Function<String, String> procReader) {
        // Réutilise l'injection de lecture : la présence du nœud GPU est lue comme un contenu non nul.
        return read(procReader, "/dev/dri/renderD128") == null ? "absent" : "present";
    }

    private static boolean mentionsWsl(String content) {
        if (content == null) {
            return false;
        }
        String lower = content.toLowerCase(Locale.ROOT);
        return lower.contains("microsoft") || lower.contains("wsl");
    }

    private static String read(Function<String, String> source, String key) {
        return source == null ? null : source.apply(key);
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }
}
