package fr.claudegateway.runner.video.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import fr.claudegateway.runner.OperatingSystem;

/** Le navigateur Linux du portail (F-307 / SF-307-02), pris à un vrai serveur HTTP local. */
class ChromeHeadlessBundleTest {

    @TempDir Path temp;

    private BrowserPortalFixture portal;
    private final List<String> said = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        portal = new BrowserPortalFixture();
    }

    @AfterEach
    void tearDown() {
        portal.close();
    }

    private ChromeHeadlessBundle bundle(OperatingSystem os, String arch) {
        return new ChromeHeadlessBundle(temp.resolve("tools"), os, arch, portal.url(), () -> "jeton",
                HttpClient::newHttpClient, portal.signatureCheck());
    }

    @Test
    void nominal_leLanceurEstEnPlaceEtExecutable_uneSeuleFois() {
        ChromeHeadlessBundle bundle = bundle(OperatingSystem.LINUX, "amd64");

        Path shell = bundle.ensure(said::add);

        assertEquals(temp.resolve("tools/video-browser-" + ChromeHeadlessBundle.VERSION + "/chrome-headless-shell"),
                shell);
        assertTrue(Files.isExecutable(shell));
        assertTrue(Files.isExecutable(shell.resolveSibling("browser/chrome-headless-shell")));
        assertTrue(said.get(0).contains("le navigateur Linux du rendu depuis le portail"), said.toString());

        bundle.ensure(said::add);
        assertEquals(1, portal.downloads(), "déjà en place : rien n'est retéléchargé");
    }

    @Test
    void uneSignatureInvalideNInstalleRien() {
        portal.breakSignature();

        RenderFailure failure = assertThrows(RenderFailure.class,
                () -> bundle(OperatingSystem.LINUX, "amd64").ensure(said::add));

        assertTrue(failure.getMessage().contains("signature"), failure.getMessage());
        assertEquals(0, portal.downloads());
        assertFalse(Files.exists(temp.resolve("tools/video-browser-" + ChromeHeadlessBundle.VERSION)));
    }

    @Test
    void unManifesteDUnAutreChromeEstRefuse() throws Exception {
        portal.publish("151.0.0.1");

        RenderFailure failure = assertThrows(RenderFailure.class,
                () -> bundle(OperatingSystem.LINUX, "amd64").ensure(said::add));

        assertTrue(failure.getMessage().contains("chrome 151.0.0.1"), failure.getMessage());
        assertEquals(0, portal.downloads());
    }

    @Test
    void linuxX64Seulement() {
        assertTrue(bundle(OperatingSystem.LINUX, "amd64").supported());
        assertFalse(bundle(OperatingSystem.LINUX, "aarch64").supported());
        assertFalse(bundle(OperatingSystem.WINDOWS, "amd64").supported());
        assertFalse(bundle(OperatingSystem.MACOS, "aarch64").supported());
        assertThrows(RenderFailure.class, () -> bundle(OperatingSystem.MACOS, "aarch64").ensure(said::add));
        assertEquals(0, portal.downloads());
    }
}
