package fr.claudegateway.runner.video.render;

import java.net.http.HttpClient;
import java.nio.file.Path;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Supplier;

import fr.claudegateway.runner.OperatingSystem;

/**
 * <b>Le navigateur Linux du rendu, servi par le portail</b> (F-307 / SF-307-02) : un {@code chrome-headless-shell} avec
 * ses bibliothèques et ses polices, pour un poste Linux ou WSL qui n'a pas de navigateur utilisable. Personne n'a rien
 * à installer, et aucun {@code sudo} n'est demandé.
 *
 * <p>C'est un paquet <b>séparé</b> de la chaîne vidéo ({@link VideoToolchainBundle}) : un poste qui l'a déjà ne la
 * retélécharge pas, et ceux qui ont un Chrome (Windows et macOS compris) ne récupèrent rien.</p>
 */
public final class ChromeHeadlessBundle {

    /** La version du paquet — égale à {@code BROWSER_VERSION} de {@code tools/video-toolchain/versions.env}. */
    public static final String VERSION = "chrome-headless-152.0.7977.30-r1";
    /** La version de Chrome épinglée par hyperframes {@value RenderToolchain#HYPERFRAMES_VERSION}. */
    public static final String CHROME_VERSION = "152.0.7977.30";
    static final String KIND = "video-browser";
    static final String PLATFORM = "linux-x64";
    /** Le lanceur : il pose bibliothèques et polices pour ce seul processus, puis cède la place au navigateur. */
    static final String LAUNCHER = "chrome-headless-shell";
    private static final String BINARY = "browser/chrome-headless-shell";

    private final boolean supported;
    private final PortalPackage portal;

    /** Mêmes paramètres que {@link VideoToolchainBundle}. */
    public ChromeHeadlessBundle(Path toolsDir, OperatingSystem os, String arch, String gatewayBaseUrl,
            Supplier<String> token, Supplier<HttpClient> client, BiPredicate<byte[], String> signatureCheck) {
        this.supported = PLATFORM.equals(VideoToolchainBundle.platformOf(os, arch));
        this.portal = new PortalPackage(new PortalPackage.Spec(VERSION, KIND, "video-browser-" + VERSION,
                "le navigateur Linux du rendu", "du navigateur Linux du rendu",
                "chrome-headless-shell " + CHROME_VERSION + ", ses bibliothèques et ses polices", "chrome",
                CHROME_VERSION, List.of(LAUNCHER, BINARY, "fonts.conf"), List.of(LAUNCHER, BINARY)),
                toolsDir, PLATFORM, gatewayBaseUrl, token, client, signatureCheck);
    }

    /** Ce système a-t-il un paquet ? Linux x64 seulement. */
    public boolean supported() {
        return supported;
    }

    /** L'avancement du téléchargement en cours, en clair (vide hors téléchargement). */
    public String progress() {
        return portal.progress();
    }

    /**
     * Le navigateur à lancer — récupéré depuis le portail s'il n'est pas déjà en place.
     *
     * @throws RenderFailure la cause précise et le remède
     */
    public Path ensure(Consumer<String> say) {
        if (!supported) {
            throw new RenderFailure("Le portail n'a pas de navigateur pour ce système.",
                    "Installez Google Chrome ou Chromium sur ce poste, puis relancez video_render.");
        }
        return portal.ensure(say).resolve(LAUNCHER);
    }
}
