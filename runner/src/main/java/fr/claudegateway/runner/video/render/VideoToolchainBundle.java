package fr.claudegateway.runner.video.render;

import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Supplier;

import fr.claudegateway.runner.OperatingSystem;

/**
 * <b>La chaîne vidéo servie par le portail</b> (F-215 / SF-215-06) : Node 22, hyperframes, GSAP et ffmpeg/ffprobe en
 * <b>un paquet signé</b>, pris à la gateway que ce runner joint déjà — plus jamais sur internet.
 *
 * <h2>Pourquoi</h2>
 * <p>Le 2026-10-25, sur un poste derrière le proxy d'une banque, le rapatriement de Node depuis {@code nodejs.org}
 * a reçu un {@code HTTP 403} ; npm, le Chrome d'HyperFrames et ffmpeg dépendaient eux aussi d'internet. Le portail,
 * lui, est joignable par définition : c'est par lui que le poste travaille.</p>
 *
 * <p>La récupération (signature, empreinte, reprise, installation d'un bloc) est celle de {@link PortalPackage}.</p>
 */
public final class VideoToolchainBundle {

    /** La version du paquet que ce runner demande — égale à {@code TOOLCHAIN_VERSION} de {@code tools/video-toolchain}. */
    public static final String VERSION = "0.8.193-r1";
    /** Le préfixe des routes de la gateway (contrat). */
    public static final String ROUTE = "/runner/toolchain/video/";
    /** L'en-tête qui porte le jeton runner (contrat, D9). */
    public static final String TOKEN_HEADER = "X-Runner-Token";
    /** Les plateformes qui ont un paquet (contrat). */
    public static final List<String> PLATFORMS = List.of("darwin-arm64", "darwin-x64", "linux-x64", "win-x64");
    /** Le genre écrit dans le manifeste. */
    static final String KIND = "video-toolchain";
    private static final String HYPERFRAMES = "hyperframes/node_modules/hyperframes/bin/hyperframes.mjs";
    private static final String GSAP = "hyperframes/node_modules/gsap/dist/gsap.min.js";

    private final OperatingSystem os;
    private final String platform;
    private final PortalPackage portal;

    /**
     * @param signatureCheck la vérification Ed25519 du manifeste — en production, la clé embarquée du runner
     *                       ({@code UpdateVerifier.embedded()::signatureValid})
     */
    public VideoToolchainBundle(Path toolsDir, OperatingSystem os, String arch, String gatewayBaseUrl,
            Supplier<String> token, Supplier<HttpClient> client, BiPredicate<byte[], String> signatureCheck) {
        this.os = os == null ? OperatingSystem.OTHER : os;
        this.platform = platformOf(this.os, arch);
        this.portal = new PortalPackage(spec(this.os), toolsDir, platform, gatewayBaseUrl, token, client,
                signatureCheck);
    }

    private static PortalPackage.Spec spec(OperatingSystem os) {
        String exe = os == OperatingSystem.WINDOWS ? ".exe" : "";
        String node = os == OperatingSystem.WINDOWS ? "node/node.exe" : "node/bin/node";
        return new PortalPackage.Spec(VERSION, KIND, "video-toolchain-" + VERSION, "la chaîne vidéo",
                "de la chaîne vidéo", "Node 22, hyperframes " + RenderToolchain.HYPERFRAMES_VERSION
                        + ", GSAP, ffmpeg", "hyperframes", RenderToolchain.HYPERFRAMES_VERSION,
                List.of(node, HYPERFRAMES, GSAP, "ffmpeg/ffmpeg" + exe, "ffmpeg/ffprobe" + exe),
                List.of(node, "ffmpeg/ffmpeg" + exe, "ffmpeg/ffprobe" + exe));
    }

    /** La plateforme d'un paquet ({@code darwin-arm64}…), ou {@code null} si ce système n'en a pas. */
    public static String platformOf(OperatingSystem os, String arch) {
        String cpu = switch (arch == null ? "" : arch.toLowerCase(Locale.ROOT)) {
            case "amd64", "x86_64", "x64" -> "x64";
            case "aarch64", "arm64" -> "arm64";
            default -> null;
        };
        if (cpu == null || os == null) {
            return null;
        }
        String candidate = switch (os) {
            case WINDOWS -> "win-" + cpu;
            case MACOS -> "darwin-" + cpu;
            case LINUX -> "linux-" + cpu;
            default -> null;
        };
        return PLATFORMS.contains(candidate) ? candidate : null;
    }

    /** La plateforme de ce poste, ou {@code null} si aucun paquet n'existe pour elle. */
    public String platform() {
        return platform;
    }

    /** Ce système a-t-il un paquet ? */
    public boolean supported() {
        return platform != null;
    }

    /** L'avancement du téléchargement en cours, en clair (vide hors téléchargement). */
    public String progress() {
        return portal.progress();
    }

    /** Le dossier du paquet en place. */
    public Path home() {
        return portal.home();
    }

    /** Le paquet déjà en place sur ce poste (marqueur et fichiers présents), sans rien télécharger. */
    public Optional<Installed> installed() {
        return portal.installed() ? Optional.of(layout(home())) : Optional.empty();
    }

    /**
     * Le paquet en place — récupéré depuis le portail s'il le faut.
     *
     * @param say ce qui se dit pendant l'attente
     * @throws RenderFailure la cause précise et le remède
     */
    public Installed ensure(Consumer<String> say) {
        if (platform == null) {
            throw new RenderFailure("Le portail n'a pas de chaîne vidéo pour ce système (" + os + ").",
                    "Demandez à votre support d'installer Node.js 22 LTS et hyperframes "
                            + RenderToolchain.HYPERFRAMES_VERSION + " sur ce poste ; je les utiliserai tels quels.");
        }
        return layout(portal.ensure(say));
    }

    private Installed layout(Path home) {
        boolean windows = os == OperatingSystem.WINDOWS;
        return new Installed(home, home.resolve(windows ? "node/node.exe" : "node/bin/node"),
                home.resolve(HYPERFRAMES), home.resolve(GSAP),
                home.resolve(windows ? "ffmpeg/ffmpeg.exe" : "ffmpeg/ffmpeg"),
                home.resolve(windows ? "ffmpeg/ffprobe.exe" : "ffmpeg/ffprobe"));
    }

    /**
     * Le paquet en place.
     *
     * @param home        son dossier
     * @param node        Node 22
     * @param hyperframes le point d'entrée {@code hyperframes.mjs}
     * @param gsap        {@code gsap.min.js}
     * @param ffmpeg      ffmpeg
     * @param ffprobe     ffprobe
     */
    public record Installed(Path home, Path node, Path hyperframes, Path gsap, Path ffmpeg, Path ffprobe) {
    }

    static String sha256(Path file) throws IOException {
        return PortalPackage.sha256(file);
    }
}
