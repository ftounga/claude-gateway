package fr.claudegateway.runner.video.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import fr.claudegateway.runner.OperatingSystem;

/** Le choix du navigateur du rendu (F-307 / SF-307-02) : celui du poste d'abord, celui du portail sinon. */
class RenderToolchainBrowserTest {

    @TempDir Path temp;

    private BrowserPortalFixture portal;
    private Path tools;
    private Path chrome;
    private Optional<Path> found = Optional.empty();
    private Map<String, String> env = Map.of();
    private final FakeProcesses processes = new FakeProcesses();
    private final List<String> said = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        portal = new BrowserPortalFixture();
        tools = Files.createDirectories(temp.resolve("tools"));
        chrome = Files.writeString(temp.resolve("google-chrome"), "");
        for (String platform : List.of("node/bin/node", "node/node.exe", "hyperframes/node_modules/hyperframes/bin/"
                + "hyperframes.mjs", "hyperframes/node_modules/gsap/dist/gsap.min.js", "ffmpeg/ffmpeg", "ffmpeg/ffprobe",
                "ffmpeg/ffmpeg.exe", "ffmpeg/ffprobe.exe", ".complete")) {
            Path file = tools.resolve("video-toolchain-" + VideoToolchainBundle.VERSION).resolve(platform);
            Files.createDirectories(file.getParent());
            Files.writeString(file, "");
        }
    }

    @AfterEach
    void tearDown() {
        portal.close();
    }

    private RenderToolchain toolchain(OperatingSystem os, String arch, String portalUrl) {
        // La chaîne vidéo est déjà en place, et son portail est une adresse morte : elle n'est jamais redemandée.
        VideoToolchainBundle chain = new VideoToolchainBundle(tools, os, arch, "http://127.0.0.1:1/api",
                () -> "jeton", HttpClient::newHttpClient, (m, s) -> true);
        ChromeHeadlessBundle browser = new ChromeHeadlessBundle(tools, os, arch, portalUrl, () -> "jeton",
                HttpClient::newHttpClient, portal.signatureCheck());
        return new RenderToolchain(tools, os, processes, chain, browser, name -> null, null, any -> found,
                "/usr/bin", name -> env.get(name), path -> null);
    }

    private RenderToolchain.Prepared prepareLinux() {
        return toolchain(OperatingSystem.LINUX, "amd64", portal.url()).prepare(said::add);
    }

    private String portalShell() {
        return tools.resolve("video-browser-" + ChromeHeadlessBundle.VERSION).resolve("chrome-headless-shell")
                .toString();
    }

    @Test
    void sansNavigateurCeluiDuPortailEstPrisSansGeste() {
        RenderToolchain.Prepared prepared = prepareLinux();

        assertEquals(portalShell(), prepared.env().get("HYPERFRAMES_BROWSER_PATH"));
        assertFalse(prepared.env().containsKey("LD_LIBRARY_PATH"), "Node et ffmpeg gardent les leurs");
        assertTrue(prepared.report().contains("servi par le portail"), prepared.report());
        assertTrue(processes.ran.stream().anyMatch(c -> c.contains("about:blank")), "essayé avant d'être retenu");
        assertTrue(said.stream().anyMatch(s -> s.contains("rien à installer")), said.toString());
    }

    @Test
    void sousWslLeChromeWindowsEstEcarteAuProfitDuPortail() throws IOException {
        env = Map.of("WSL_DISTRO_NAME", "Ubuntu");
        found = Optional.of(Files.writeString(temp.resolve("chrome.exe"), ""));

        RenderToolchain.Prepared prepared = prepareLinux();

        assertEquals(portalShell(), prepared.env().get("HYPERFRAMES_BROWSER_PATH"));
        assertTrue(prepared.report().contains("ne se pilote pas depuis WSL"), prepared.report());
        assertFalse(processes.ran.stream().anyMatch(c -> c.get(0).endsWith("chrome.exe")), "jamais lancé");
    }

    @Test
    void unNavigateurLinuxUtilisableRestePrioritaire() {
        found = Optional.of(chrome);

        RenderToolchain.Prepared prepared = prepareLinux();

        assertEquals(chrome.toString(), prepared.env().get("HYPERFRAMES_BROWSER_PATH"));
        assertEquals(0, portal.downloads());
    }

    @Test
    void unNavigateurQuiNeDemarrePasOuIntrouvableEstRemplace() {
        found = Optional.of(chrome);
        processes.broken = chrome.toString();
        assertEquals(portalShell(), prepareLinux().env().get("HYPERFRAMES_BROWSER_PATH"));
        assertTrue(said.stream().anyMatch(s -> s.contains("ne démarre pas")), said.toString());

        found = Optional.of(temp.resolve("absent"));
        assertEquals(portalShell(), prepareLinux().env().get("HYPERFRAMES_BROWSER_PATH"));
        assertEquals(1, portal.downloads());
    }

    @Test
    void portailInjoignableOuNavigateurRefuseSontDitsAvecLeRemede() {
        RenderFailure unreachable = assertThrows(RenderFailure.class,
                () -> toolchain(OperatingSystem.LINUX, "amd64", "http://127.0.0.1:1/api").prepare(said::add));
        assertTrue(unreachable.getMessage().contains("aucun Chrome"), unreachable.getMessage());
        assertTrue(unreachable.getMessage().contains("n'a pas pu être joint"), unreachable.getMessage());
        assertTrue(unreachable.remedy().contains("Linux"), unreachable.remedy());

        processes.broken = portalShell();
        RenderFailure refused = assertThrows(RenderFailure.class, this::prepareLinux);
        assertTrue(refused.getMessage().contains("ne démarre pas"), refused.getMessage());
        assertTrue(refused.remedy().contains("politique"), refused.remedy());
    }

    @Test
    void windowsEtMacosNeDemandentJamaisLePaquet() throws IOException {
        for (OperatingSystem os : List.of(OperatingSystem.WINDOWS, OperatingSystem.MACOS)) {
            RenderFailure none = assertThrows(RenderFailure.class,
                    () -> toolchain(os, "amd64", portal.url()).prepare(said::add));
            assertTrue(none.getMessage().contains("Aucun Chrome ni Edge trouvé"), none.getMessage());
        }
        found = Optional.of(chrome);
        assertEquals(chrome.toString(), toolchain(OperatingSystem.WINDOWS, "amd64", portal.url()).prepare(said::add)
                .env().get("HYPERFRAMES_BROWSER_PATH"));
        assertFalse(processes.ran.stream().anyMatch(c -> c.get(0).equals(chrome.toString())), "aucune sonde ajoutée");

        assertEquals(0, portal.downloads());
    }

    /** Node répond ; tout navigateur démarre, sauf celui désigné cassé. */
    private static final class FakeProcesses implements RenderProcesses {
        private final List<List<String>> ran = new ArrayList<>();
        private String broken = "";

        @Override
        public Result run(List<String> command, Path workingDir, Map<String, String> env, long timeoutMs) {
            ran.add(command);
            if (command.get(0).equals(broken)) {
                return new Result(127, List.of("error while loading shared libraries: libnss3.so"), false);
            }
            return new Result(0, List.of("v22.22.1"), false);
        }

        @Override
        public long launchDetached(List<String> command, Path workingDir, Map<String, String> env, Path log) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean alive(long pid) {
            return false;
        }
    }
}
