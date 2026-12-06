package fr.claudegateway.runner.teamsuia;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

/** F-283 / SF-283-04 — combinaison, supervision du processus d'écoute, appui. */
class TeamsHotkeyTest {

    /** Un processus simulé dont la sortie est écrite d'avance. */
    private static Process fake(String stdout) {
        return new Process() {
            @Override
            public OutputStream getOutputStream() {
                return OutputStream.nullOutputStream();
            }

            @Override
            public InputStream getInputStream() {
                return new ByteArrayInputStream(stdout.getBytes(StandardCharsets.UTF_8));
            }

            @Override
            public InputStream getErrorStream() {
                return InputStream.nullInputStream();
            }

            @Override
            public int waitFor() {
                return 0;
            }

            @Override
            public int exitValue() {
                return 0;
            }

            @Override
            public void destroy() {
            }
        };
    }

    @Test
    void combinaisons() {
        HotkeyCombo combo = HotkeyCombo.parse("ctrl+alt+t").orElseThrow();
        assertEquals(HotkeyCombo.CONTROL | HotkeyCombo.ALT, combo.modifiers());
        assertEquals('T', combo.key());
        assertEquals("Ctrl+Alt+T", combo.label());
        assertEquals(0x78, HotkeyCombo.parse("Win+F9").orElseThrow().key());
        assertTrue(HotkeyCombo.parse("Shift+T").isEmpty(), "une lettre sans Ctrl/Alt/Win volerait la frappe");
        assertTrue(HotkeyCombo.parse("Ctrl+Alt+Entrée").isEmpty());
        assertTrue(HotkeyCombo.parse("Ctrl+A+B").isEmpty());
    }

    @Test
    void unAppuiPrevientLaGatewayEtLaCombinaisonVaAuScript() throws Exception {
        AtomicReference<List<String>> command = new AtomicReference<>();
        List<String> logs = new ArrayList<>();
        TeamsHotkey hotkey = new TeamsHotkey("powershell.exe", cmd -> {
            command.set(cmd);
            return fake("READY\nALIVE\nHOTKEY\n");
        }, logs::add);
        CountDownLatch pressed = new CountDownLatch(1);
        hotkey.onPress(pressed::countDown);

        String verdict = hotkey.runOnce(List.of("x"), "Ctrl+Alt+T");
        assertEquals("processus terminé", verdict);
        assertTrue(pressed.await(5, TimeUnit.SECONDS), "l'appui est relayé");
        assertTrue(hotkey.state().contains("actif"), hotkey.state());

        command.set(null);
        assertNull(hotkey.apply(true, "Ctrl+Alt+Y"));
        for (int i = 0; i < 100 && command.get() == null; i++) {
            Thread.sleep(20);
        }
        hotkey.stop();
        assertNotNull(command.get());
        String script = new String(Base64.getDecoder().decode(command.get().get(command.get().size() - 1)),
                StandardCharsets.UTF_16LE);
        assertTrue(script.contains("$Modifiers = 3"), "Ctrl(2)+Alt(1)");
        assertTrue(script.contains("$Key = 89"), "Y");
        assertTrue(script.contains("RegisterHotKey"));
    }

    @Test
    void combinaisonPriseEtReglagesRefuses() {
        TeamsHotkey hotkey = new TeamsHotkey("powershell.exe", cmd -> fake("CGERR:hotkey_taken:prise\n"), s -> { });
        assertEquals("hotkey_taken:prise", hotkey.runOnce(List.of("x"), "Ctrl+Alt+T"));
        assertNotNull(hotkey.apply(true, "T"));
        assertNotNull(new TeamsHotkey(null, cmd -> fake(""), s -> { }).apply(true, "Ctrl+Alt+T"));
        assertNull(hotkey.apply(false, null));
        assertEquals("désactivé", hotkey.state());
    }

    @Test
    void deuxAppuisRapprochesNEnFontQuUn() throws Exception {
        TeamsHotkey hotkey = new TeamsHotkey("powershell.exe", cmd -> fake(""), s -> { });
        CountDownLatch pressed = new CountDownLatch(2);
        hotkey.onPress(pressed::countDown);
        hotkey.press();
        hotkey.press();
        assertTrue(!pressed.await(500, TimeUnit.MILLISECONDS) && pressed.getCount() == 1);
    }
}
