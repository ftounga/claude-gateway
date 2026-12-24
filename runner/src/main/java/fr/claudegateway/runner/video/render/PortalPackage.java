package fr.claudegateway.runner.video.render;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import fr.claudegateway.runner.RunnerActivity;

/**
 * <b>Un paquet signé servi par le portail</b> (F-215 / SF-215-06, partagé depuis F-307 / SF-307-02) : la chaîne vidéo
 * ({@link VideoToolchainBundle}) et le navigateur Linux ({@link ChromeHeadlessBundle}) suivent la même mécanique.
 *
 * <h2>Garde-fous</h2>
 * <ol>
 *   <li>Le <b>manifeste</b> (empreinte et taille de chaque paquet) est <b>signé</b> avec la clé de mise à jour du
 *       runner (F-111), vérifiée avec la clé embarquée : un proxy qui intercepte TLS ou une gateway compromise ne
 *       peuvent pas servir un autre paquet.</li>
 *   <li>Le paquet téléchargé doit avoir la <b>taille</b> et le <b>sha256</b> du manifeste, sinon il est supprimé.</li>
 *   <li>Il est extrait en Java ({@link TarGz} : aucun lien, aucune entrée hors du dossier) dans un dossier
 *       temporaire, puis déplacé d'un bloc ; un marqueur de complétude dit « en place ». Rien n'est jamais laissé à
 *       moitié écrit.</li>
 *   <li>Un téléchargement interrompu <b>reprend</b> où il s'était arrêté ({@code Range}).</li>
 * </ol>
 *
 * <p>Un seul téléchargement à la fois dans ce processus, quel que soit le paquet et l'appelant.</p>
 */
final class PortalPackage {

    /** Au-delà, ce n'est plus le paquet attendu. */
    static final long MAX_BUNDLE_BYTES = 1024L * 1024 * 1024;
    static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(60);

    private static final ReentrantLock LOCK = new ReentrantLock();
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String MARKER = ".complete";

    /**
     * Ce qui distingue un paquet d'un autre.
     *
     * @param version       sa version, segment de la route et du stockage
     * @param kind          le genre écrit dans le manifeste
     * @param folder        le nom de son dossier d'installation
     * @param the           son nom avec article (« la chaîne vidéo »)
     * @param of            le même, au génitif (« de la chaîne vidéo »)
     * @param contents      ce qu'il apporte, pour la phrase d'attente
     * @param pinnedField   le champ du manifeste qui porte la version épinglée du contenu
     * @param pinnedVersion la valeur attendue de ce champ
     * @param files         les fichiers sans lesquels il est incomplet
     * @param executables   ceux qui doivent être exécutables
     */
    record Spec(String version, String kind, String folder, String the, String of, String contents,
            String pinnedField, String pinnedVersion, List<String> files, List<String> executables) {
    }

    private final Spec spec;
    private final Path toolsDir;
    private final String platform;
    private final String gatewayBaseUrl;
    private final Supplier<String> token;
    private final Supplier<HttpClient> client;
    private final BiPredicate<byte[], String> signatureCheck;
    private volatile String progress = "";

    PortalPackage(Spec spec, Path toolsDir, String platform, String gatewayBaseUrl, Supplier<String> token,
            Supplier<HttpClient> client, BiPredicate<byte[], String> signatureCheck) {
        this.spec = spec;
        this.toolsDir = toolsDir;
        this.platform = platform;
        this.gatewayBaseUrl = gatewayBaseUrl == null ? "" : gatewayBaseUrl.replaceAll("/+$", "");
        this.token = token;
        this.client = client;
        this.signatureCheck = signatureCheck;
    }

    /** L'avancement du téléchargement en cours, en clair (vide hors téléchargement). */
    String progress() {
        return progress;
    }

    /** Le dossier du paquet en place. */
    Path home() {
        return toolsDir.resolve(spec.folder());
    }

    /** Le paquet est-il en place (marqueur et fichiers présents) ? */
    boolean installed() {
        return Files.isRegularFile(home().resolve(MARKER)) && missing(home()) == null;
    }

    /**
     * Le dossier du paquet en place — récupéré depuis le portail s'il le faut. La plateforme doit avoir un paquet :
     * c'est à l'appelant de le vérifier.
     *
     * @throws RenderFailure la cause précise et le remède
     */
    Path ensure(Consumer<String> say) {
        Consumer<String> tell = say == null ? m -> { } : say;
        LOCK.lock();
        try (RunnerActivity.Scope ignored = RunnerActivity.begin(RunnerActivity.DOWNLOAD)) {
            return installed() ? home() : fetch(tell);
        } finally {
            progress = "";
            LOCK.unlock();
        }
    }

    private String missing(Path dir) {
        return spec.files().stream().filter(f -> !Files.isRegularFile(dir.resolve(f))).findFirst().orElse(null);
    }

    // ------------------------------------------------------------------ récupération

    private Path fetch(Consumer<String> say) {
        String clearToken = token == null ? "" : String.valueOf(token.get()).strip();
        if (clearToken.isEmpty() || "null".equals(clearToken)) {
            throw new RenderFailure("Ce poste n'a pas de jeton runner : je ne peux pas demander " + spec.the() + " au "
                    + "portail.", "Réappairez ce poste depuis la Forge (« Réappairer ce poste… »), puis relancez.");
        }
        if (gatewayBaseUrl.isEmpty()) {
            throw new RenderFailure("L'adresse du portail est inconnue de ce runner.",
                    "Relancez le runner avec l'adresse de la gateway (--gateway), puis relancez.");
        }
        String base = gatewayBaseUrl + VideoToolchainBundle.ROUTE + spec.version();
        progress = "lecture du manifeste";
        byte[] manifestBytes = getBytes(base + "/manifest", clearToken, "le manifeste");
        String signature = new String(getBytes(base + "/signature", clearToken, "la signature"),
                StandardCharsets.US_ASCII).strip();
        if (!signatureCheck.test(manifestBytes, signature)) {
            throw new RenderFailure("La signature du manifeste " + spec.of() + " servi par le portail n'est pas "
                    + "valide pour la clé de ce runner : rien n'est téléchargé ni installé.",
                    "Prévenez l'administrateur du portail (manifeste " + spec.version() + " à re-signer). Rien à faire "
                            + "sur votre poste.");
        }
        Entry entry = entry(manifestBytes);
        say.accept("Premier rendu vidéo : je récupère " + spec.the() + " depuis le portail (" + spec.contents()
                + "), ≈ " + mib(entry.size())
                + ", une seule fois, dans le dossier d'outils du runner. Rien n'est pris sur internet.");
        Path part = toolsDir.resolve(spec.folder() + "-" + platform + ".tar.gz.part");
        Path staging = null;
        try {
            Files.createDirectories(toolsDir);
            download(base + "/" + platform, clearToken, part, entry, say);
            progress = "vérification et installation";
            staging = toolsDir.resolve(spec.folder() + ".staging-"
                    + UUID.randomUUID().toString().substring(0, 8));
            TarGz.extract(part, staging);
            String missing = missing(staging);
            if (missing != null) {
                throw new IOException("paquet incomplet (" + missing + " absent)");
            }
            checkBundleJson(staging);
            for (String executable : spec.executables()) {
                staging.resolve(executable).toFile().setExecutable(true, false);
            }
            Files.writeString(staging.resolve(MARKER), entry.sha256() + "\n", StandardCharsets.US_ASCII);
            Path home = home();
            deleteQuietly(home);
            Files.move(staging, home, StandardCopyOption.ATOMIC_MOVE);
            staging = null;
            Files.deleteIfExists(part);
            say.accept(capitalized(spec.the()) + " est en place : " + home + " (" + mib(entry.size())
                    + " récupérés depuis le portail). Plus rien à télécharger ensuite.");
            return home;
        } catch (RenderFailure failure) {
            throw failure;
        } catch (IOException | RuntimeException e) {
            throw new RenderFailure(capitalized(spec.the()) + " du portail : installation impossible ("
                    + reason(e) + ").", "Vérifiez l'espace disque du dossier d'outils (" + toolsDir
                    + "), puis relancez : rien n'a été laissé à moitié installé.");
        } finally {
            deleteQuietly(staging);
        }
    }

    /** Le paquet de cette plateforme d'après le manifeste vérifié. */
    private Entry entry(byte[] manifestBytes) {
        JsonNode manifest;
        try {
            manifest = MAPPER.readTree(manifestBytes);
        } catch (IOException e) {
            throw invalidManifest("illisible");
        }
        if (!spec.kind().equals(manifest.path("kind").asText())
                || !spec.version().equals(manifest.path("version").asText())) {
            throw invalidManifest("ce n'est pas " + spec.the() + " " + spec.version());
        }
        if (!spec.pinnedVersion().equals(manifest.path(spec.pinnedField()).asText())) {
            throw invalidManifest(spec.pinnedField() + " " + manifest.path(spec.pinnedField()).asText()
                    + " au lieu de " + spec.pinnedVersion());
        }
        JsonNode bundle = manifest.path("bundles").path(platform);
        String sha256 = bundle.path("sha256").asText("").toLowerCase(Locale.ROOT);
        long size = bundle.path("size").asLong(-1);
        if (bundle.isMissingNode()) {
            throw new RenderFailure("Le portail ne sert pas " + spec.the() + " " + spec.version() + " pour "
                    + platform + ".",
                    "Prévenez l'administrateur du portail (paquet " + platform + " à publier). Rien à faire sur "
                            + "votre poste.");
        }
        if (!sha256.matches("[0-9a-f]{64}") || size <= 0 || size > MAX_BUNDLE_BYTES) {
            throw invalidManifest("empreinte ou taille du paquet " + platform + " invalide");
        }
        return new Entry(sha256, size);
    }

    private RenderFailure invalidManifest(String why) {
        return new RenderFailure("Le manifeste " + spec.of() + " servi par le portail est invalide (" + why + ").",
                "Prévenez l'administrateur du portail. Rien à faire sur votre poste.");
    }

    /**
     * Télécharge le paquet dans {@code part}, en reprenant un {@code .part} précédent, puis vérifie taille et sha256.
     * Un fichier qui ne correspond pas est supprimé : le prochain essai repart de zéro.
     */
    private void download(String url, String clearToken, Path part, Entry entry, Consumer<String> say)
            throws IOException {
        long have = Files.isRegularFile(part) ? Files.size(part) : 0;
        if (have >= entry.size()) {
            if (have == entry.size() && entry.sha256().equals(sha256(part))) {
                return;
            }
            Files.deleteIfExists(part);
            have = 0;
        }
        if (have > 0) {
            say.accept("Reprise du téléchargement " + spec.of() + " à " + mib(have) + " sur " + mib(entry.size())
                    + ".");
        }
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url)).timeout(REQUEST_TIMEOUT)
                .header(VideoToolchainBundle.TOKEN_HEADER, clearToken).GET();
        if (have > 0) {
            request.header("Range", "bytes=" + have + "-");
        }
        HttpResponse<InputStream> response = send(request.build(), "le paquet " + platform);
        boolean append;
        try (InputStream body = response.body()) {
            int status = response.statusCode();
            if (status == 206 && have > 0) {
                append = true;
            } else if (status == 200) {
                append = false;
                have = 0;
            } else if (status == 416) {
                // Le reste attendu n'existe pas côté portail : ce début ne vaut plus rien, on repartira de zéro.
                Files.deleteIfExists(part);
                throw new RenderFailure("Le portail ne reconnaît pas la reprise du téléchargement " + spec.of()
                        + " (HTTP 416) : je repartirai de zéro.", "Relancez.");
            } else {
                throw httpFailure(status, "le paquet " + platform);
            }
            try (OutputStream out = Files.newOutputStream(part, append
                    ? new StandardOpenOption[] {StandardOpenOption.CREATE, StandardOpenOption.APPEND}
                    : new StandardOpenOption[] {StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                            StandardOpenOption.WRITE})) {
                byte[] buffer = new byte[65_536];
                long total = have;
                int lastQuarter = (int) (total * 4 / entry.size());
                int read;
                while ((read = body.read(buffer)) > 0) {
                    total += read;
                    if (total > entry.size()) {
                        throw new OversizedBody();
                    }
                    out.write(buffer, 0, read);
                    int percent = (int) (total * 100 / entry.size());
                    progress = "téléchargement depuis le portail : " + percent + " % de " + mib(entry.size());
                    int quarter = (int) (total * 4 / entry.size());
                    if (quarter > lastQuarter && quarter < 4) {
                        say.accept(capitalized(spec.the()) + " : " + percent + " % (" + mib(total) + " sur "
                                + mib(entry.size()) + ").");
                        lastQuarter = quarter;
                    }
                }
            }
        } catch (OversizedBody e) {
            Files.deleteIfExists(part);
            throw new RenderFailure("Le portail envoie un paquet plus gros que le manifeste signé ne l'annonce : je "
                    + "l'ai supprimé, rien n'est installé.", "Prévenez l'administrateur du portail. Rien à faire "
                    + "sur votre poste.");
        } catch (IOException e) {
            throw wrapNetwork(e, "le paquet " + platform);
        }
        long size = Files.size(part);
        if (size < entry.size()) {
            throw new RenderFailure("Le téléchargement " + spec.of() + " s'est interrompu à " + mib(size) + " sur "
                    + mib(entry.size()) + ".", "Relancez : le téléchargement reprendra où il s'est arrêté.");
        }
        if (!entry.sha256().equals(sha256(part))) {
            Files.deleteIfExists(part);
            throw new RenderFailure("Le paquet " + spec.of() + " reçu ne correspond pas au manifeste signé (paquet "
                    + "altéré ou tronqué en route) : je l'ai supprimé, rien n'est installé.",
                    "Relancez. Si cela se reproduit, prévenez l'administrateur du portail.");
        }
    }

    private byte[] getBytes(String url, String clearToken, String what) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(REQUEST_TIMEOUT)
                .header(VideoToolchainBundle.TOKEN_HEADER, clearToken).GET().build();
        HttpResponse<InputStream> response = send(request, what);
        try (InputStream body = response.body()) {
            if (response.statusCode() != 200) {
                throw httpFailure(response.statusCode(), what);
            }
            byte[] bytes = body.readNBytes(256 * 1024);
            if (bytes.length == 0) {
                throw new RenderFailure("Le portail a renvoyé " + what + " " + spec.of() + " vide.",
                        "Prévenez l'administrateur du portail. Rien à faire sur votre poste.");
            }
            return bytes;
        } catch (IOException e) {
            throw wrapNetwork(e, what);
        }
    }

    private HttpResponse<InputStream> send(HttpRequest request, String what) {
        try {
            return client.get().send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (IOException e) {
            throw wrapNetwork(e, what);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RenderFailure("Récupération " + spec.of() + " interrompue.", "Relancez.");
        }
    }

    private RenderFailure httpFailure(int status, String what) {
        return switch (status) {
            case 401 -> new RenderFailure("Le portail a refusé le jeton de ce poste en demandant " + what
                    + " " + spec.of() + " (HTTP 401).", "Réappairez ce poste depuis la Forge (« Réappairer ce "
                    + "poste… »), puis relancez.");
            case 404 -> new RenderFailure("Le portail ne sert pas " + spec.the() + " " + spec.version()
                    + (what.startsWith("le paquet") ? " pour " + platform : "") + " (HTTP 404 sur " + what + ").",
                    "Prévenez l'administrateur du portail : ce paquet n'y est pas encore publié. Rien à faire sur "
                            + "votre poste.");
            default -> new RenderFailure("Le portail a répondu HTTP " + status + " en servant " + what
                    + " " + spec.of() + ".", "Relancez dans un moment ; si cela persiste, prévenez l'administrateur "
                    + "du portail.");
        };
    }

    private RenderFailure wrapNetwork(IOException e, String what) {
        String cause = e instanceof HttpTimeoutException ? "délai dépassé"
                : e instanceof ConnectException ? "connexion refusée" + (e.getMessage() == null ? ""
                        : " : " + e.getMessage())
                : reason(e);
        return new RenderFailure("Le portail n'a pas pu être joint pour " + what + " " + spec.of() + " (" + cause
                + ").", "C'est la même route que la connexion de ce runner à la gateway (proxy compris) : vérifiez "
                + "que le runner est bien connecté, puis relancez ; le téléchargement reprendra où il s'est "
                + "arrêté.");
    }

    /** Le corps dépasse la taille signée : le {@code .part} ne vaut plus rien. */
    private static final class OversizedBody extends IOException {
        private static final long serialVersionUID = 1L;
    }

    private void checkBundleJson(Path dir) throws IOException {
        Path file = dir.resolve("bundle.json");
        if (!Files.isRegularFile(file)) {
            throw new IOException("bundle.json absent");
        }
        JsonNode bundle = MAPPER.readTree(file.toFile());
        if (!spec.version().equals(bundle.path("version").asText())
                || !platform.equals(bundle.path("platform").asText())) {
            throw new IOException("paquet " + bundle.path("version").asText() + "/" + bundle.path("platform").asText()
                    + " au lieu de " + spec.version() + "/" + platform);
        }
    }

    private record Entry(String sha256, long size) {
    }

    // ------------------------------------------------------------------ util

    static String sha256(Path file) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[65_536];
            int read;
            while ((read = in.read(buffer)) > 0) {
                digest.update(buffer, 0, read);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static String capitalized(String text) {
        return Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    static String mib(long bytes) {
        return String.format(Locale.FRENCH, "%.0f Mo", Math.max(1, bytes / (1024.0 * 1024.0)));
    }

    private static String reason(Throwable e) {
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message.strip();
    }

    private static void deleteQuietly(Path path) {
        if (path == null || !Files.exists(path)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(path)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // Un reste temporaire ne gêne rien : il n'a pas de marqueur.
                }
            });
        } catch (IOException ignored) {
            // Idem.
        }
    }
}
