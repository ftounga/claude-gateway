package fr.claudegateway.runner.teamsuia;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

/** F-285 / SF-285-03 — la bulle « à valider » du raccourci Teams sur le poste. */
class TeamsConfirmBubbleTest {

    /** Un processus simulé qui écrit {@code output} puis se termine. */
    private static Process fake(String output) {
        return new Process() {
            @Override
            public OutputStream getOutputStream() {
                return OutputStream.nullOutputStream();
            }

            @Override
            public InputStream getInputStream() {
                return new ByteArrayInputStream(output.getBytes(StandardCharsets.UTF_8));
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
            public boolean waitFor(long timeout, TimeUnit unit) {
                return true;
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
    void leTexteVoyageEncodeJamaisEnClairDansLeScript() throws Exception {
        String text = "Teams → Lot 4 · 3 messages de Naïma'; Remove-Item C:\\ -Recurse #, à valider";
        String script = TeamsConfirmBubble.script(text);
        assertFalse(script.contains("Remove-Item"));
        assertFalse(script.contains("Naïma"));
        assertFalse(script.contains("__TEXT__"));
        assertTrue(script.contains(Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8))));
        assertTrue(script.contains("AcceptButton = $ok"));
        assertTrue(script.contains("CancelButton = $later"));
    }

    @Test
    void valideOuPlusTardSelonLaBulle() {
        List<List<String>> commands = new ArrayList<>();
        TeamsConfirmBubble yes = new TeamsConfirmBubble("powershell.exe", command -> {
            commands.add(command);
            return fake("VALIDATE\n");
        });
        assertEquals(TeamsConfirmBubble.Answer.VALIDATE, yes.ask("Teams → Lot 4 · 1 message, à valider"));
        assertTrue(commands.get(0).contains("-EncodedCommand"));

        assertEquals(TeamsConfirmBubble.Answer.LATER,
                new TeamsConfirmBubble("powershell.exe", command -> fake("LATER\n")).ask("x"));
        assertEquals(TeamsConfirmBubble.Answer.LATER,
                new TeamsConfirmBubble("powershell.exe", command -> fake("")).ask("x"));
        assertEquals(TeamsConfirmBubble.Answer.FAILED,
                new TeamsConfirmBubble("powershell.exe", command -> fake("CGERR:bubble_failed:x\n")).ask("x"));
        assertEquals(TeamsConfirmBubble.Answer.FAILED,
                new TeamsConfirmBubble(null, command -> fake("VALIDATE\n")).ask("x"));
    }

    @Test
    void laReponseDUnAppuiDitSiUneCarteAttend() throws Exception {
        TeamsHotkeyLink.PressReply pending = TeamsHotkeyLink.replyOf("{\"sent\":false,\"pending\":true,"
                + "\"collectionId\":\"c1\",\"summary\":\"Teams → Lot 4 · 2 messages, à valider\","
                + "\"message\":\"Teams → Lot 4 · 2 messages, à valider\"}");
        assertTrue(pending.pending());
        assertEquals("c1", pending.collectionId());
        assertEquals("Teams → Lot 4 · 2 messages, à valider", pending.summary());

        // Gateway ancienne : un simple message, pas de bulle.
        TeamsHotkeyLink.PressReply old = TeamsHotkeyLink.replyOf("{\"sent\":true,\"message\":\"2 message(s) envoyé(s).\"}");
        assertFalse(old.pending());
        assertEquals("2 message(s) envoyé(s).", old.message());
    }

    @Test
    void validerAppelleLaGatewayPlusTardNon() {
        TeamsHotkeyLink.PressReply reply = new TeamsHotkeyLink.PressReply("m", true, "c1", "résumé");
        AtomicInteger calls = new AtomicInteger();
        List<String> logs = new ArrayList<>();
        TeamsHotkeyLink.confirm(new TeamsConfirmBubble("powershell.exe", command -> fake("VALIDATE\n")), reply,
                () -> {
                    calls.incrementAndGet();
                    return "2 message(s) envoyé(s).";
                }, logs::add);
        assertEquals(1, calls.get());
        assertEquals(List.of("Raccourci Teams : 2 message(s) envoyé(s)."), logs);

        TeamsHotkeyLink.confirm(new TeamsConfirmBubble("powershell.exe", command -> fake("LATER\n")), reply,
                calls::toString, logs::add);
        assertEquals(1, calls.get());
        assertTrue(logs.get(1).contains("la carte attend dans le sujet"));
    }
}
