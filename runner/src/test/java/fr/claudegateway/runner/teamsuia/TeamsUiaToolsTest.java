package fr.claudegateway.runner.teamsuia;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import fr.claudegateway.runner.OperatingSystem;
import fr.claudegateway.runner.ToolOutcome;
import fr.claudegateway.runner.teams.ProcessRunner;

/** F-283 / SF-283-02 — l'outil runner avec un PowerShell simulé. */
class TeamsUiaToolsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static TeamsUiaTools tools(ProcessRunner.ProcessResult result, AtomicReference<List<String>> seen) {
        return new TeamsUiaTools("powershell.exe", (command, dir, timeout) -> {
            if (seen != null) {
                seen.set(command);
            }
            return result;
        });
    }

    private static ProcessRunner.ProcessResult stdout(String... lines) {
        return new ProcessRunner.ProcessResult(0, List.of(lines), List.of(), false);
    }

    @Test
    void lectureNominale() throws Exception {
        String json = "{\"window\":\"Conversation | David | Microsoft Teams\",\"ms\":1200,\"nodes\":["
                + "{\"d\":0,\"t\":\"Window\",\"n\":\"\",\"i\":\"\",\"c\":\"\"},"
                + "{\"d\":1,\"t\":\"Group\",\"n\":\"David\",\"i\":\"author-7\",\"c\":\"fui-ChatMessage\"},"
                + "{\"d\":1,\"t\":\"Group\",\"n\":\"\",\"i\":\"message-body-7\",\"c\":\"fui-ChatMessage\"},"
                + "{\"d\":2,\"t\":\"Text\",\"n\":\"Coucou é\",\"i\":\"\",\"c\":\"\"}]}";
        String encoded = Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8));
        AtomicReference<List<String>> seen = new AtomicReference<>();
        ToolOutcome outcome = tools(stdout("bruit", "CGUIA:" + encoded), seen).execute(TeamsUiaTools.READ, null, null);

        assertTrue(outcome.ok(), outcome.errorMessage());
        JsonNode out = MAPPER.readTree(outcome.content());
        assertEquals("David", out.path("title").asText());
        assertEquals("Coucou é", out.path("messages").get(0).path("text").asText());
        List<String> command = seen.get();
        assertEquals("powershell.exe", command.get(0));
        assertEquals("-EncodedCommand", command.get(command.size() - 2));
        String script = new String(Base64.getDecoder().decode(command.get(command.size() - 1)),
                StandardCharsets.UTF_16LE);
        assertTrue(script.contains("message-body") || script.contains("UIAutomationClient"));
        assertFalse(script.contains("SendKeys"), "lecture seule : aucun geste");
    }

    @Test
    void teamsFerme() {
        ToolOutcome outcome = tools(stdout("CGERR:teams_closed:aucune fenêtre"), null)
                .execute(TeamsUiaTools.READ, null, null);
        assertFalse(outcome.ok());
        assertEquals("teams_closed", outcome.errorCode());
        assertEquals("Teams n'est pas ouvert sur ce poste.", outcome.errorMessage());
    }

    @Test
    void aucuneConversation() {
        String json = "{\"window\":\"Activité\",\"ms\":5,\"nodes\":[{\"d\":0,\"t\":\"Window\",\"n\":\"\",\"i\":\"\",\"c\":\"\"}]}";
        ToolOutcome outcome = tools(stdout("CGUIA:" + Base64.getEncoder().encodeToString(json.getBytes())), null)
                .execute(TeamsUiaTools.READ, null, null);
        assertEquals("no_conversation", outcome.errorCode());
    }

    @Test
    void delaiDepasse() {
        ToolOutcome outcome = tools(new ProcessRunner.ProcessResult(-1, List.of(), List.of(), true), null)
                .execute(TeamsUiaTools.READ, null, null);
        assertEquals("timeout", outcome.errorCode());
    }

    @Test
    void sortieIllisibleOuEchecPowerShell() {
        assertEquals("uia_failed", tools(stdout("CGUIA:%%%"), null).execute(TeamsUiaTools.READ, null, null)
                .errorCode());
        ToolOutcome failed = tools(new ProcessRunner.ProcessResult(1, List.of(),
                List.of("#< CLIXML", "Accès refusé par la stratégie"), false), null)
                .execute(TeamsUiaTools.READ, null, null);
        assertEquals("uia_failed", failed.errorCode());
        assertTrue(failed.errorMessage().contains("Accès refusé"), failed.errorMessage());
    }

    @Test
    void capture() throws Exception {
        String jpeg = Base64.getEncoder().encodeToString(new byte[] { (byte) 0xFF, (byte) 0xD8, 1, 2 });
        ToolOutcome outcome = tools(stdout("CGIMG:1600:900:" + jpeg), null)
                .execute(TeamsUiaTools.CAPTURE, null, null);
        assertTrue(outcome.ok());
        JsonNode out = MAPPER.readTree(outcome.content());
        assertEquals("image/jpeg", out.path("mime").asText());
        assertEquals(1600, out.path("width").asInt());
        assertEquals(jpeg, out.path("base64").asText());
        assertEquals("teams_minimized", tools(stdout("CGERR:teams_minimized:réduite"), null)
                .execute(TeamsUiaTools.CAPTURE, null, null).errorCode());
    }

    @Test
    void posteNonWindows() {
        TeamsUiaTools none = new TeamsUiaTools(null, (c, d, t) -> {
            throw new AssertionError("aucun processus");
        });
        assertFalse(none.available());
        assertEquals(TeamsUiaTools.CAPABILITY_OFF, none.capability());
        assertEquals("unsupported_tool", none.execute(TeamsUiaTools.READ, null, null).errorCode());
        assertEquals(TeamsUiaTools.CAPABILITY, tools(stdout(), null).capability());
    }

    @Test
    void raccourciPousseParLaGateway() {
        TeamsUiaTools withoutHotkey = tools(stdout(), null);
        assertEquals(List.of(TeamsUiaTools.CAPABILITY, TeamsUiaTools.CAPABILITY_HISTORY,
                TeamsUiaTools.CAPABILITY_UNREAD, TeamsUiaTools.CAPABILITY_DEPOSIT), withoutHotkey.capabilities());
        assertEquals("unsupported_tool",
                withoutHotkey.execute(TeamsUiaTools.HOTKEY, MAPPER.createObjectNode(), null).errorCode());

        TeamsUiaTools tools = tools(stdout(), null).withHotkey(new TeamsHotkey("powershell.exe",
                command -> { throw new java.io.IOException("pas de processus dans ce test"); }, s -> { }));
        assertTrue(TeamsUiaTools.handles(TeamsUiaTools.HOTKEY));
        assertEquals(List.of(TeamsUiaTools.CAPABILITY, TeamsUiaTools.CAPABILITY_HISTORY,
                TeamsUiaTools.CAPABILITY_UNREAD, TeamsUiaTools.CAPABILITY_DEPOSIT, TeamsUiaTools.CAPABILITY_HOTKEY),
                tools.capabilities());

        ToolOutcome off = tools.execute(TeamsUiaTools.HOTKEY,
                MAPPER.createObjectNode().put("enabled", false).put("combo", "Ctrl+Alt+T"), null);
        assertTrue(off.ok(), off.errorMessage());
        assertTrue(off.content().contains("désactivé"));

        ToolOutcome bad = tools.execute(TeamsUiaTools.HOTKEY,
                MAPPER.createObjectNode().put("enabled", true).put("combo", "T"), null);
        assertEquals("invalid_input", bad.errorCode());
    }

    @Test
    void scriptsEmbarques() throws Exception {
        assertTrue(TeamsUiaTools.script("teams-uia-read.ps1").contains("message")
                || TeamsUiaTools.script("teams-uia-read.ps1").contains("CGUIA:"));
        assertTrue(TeamsUiaTools.script("teams-uia-capture.ps1").contains("CGIMG:"));
    }

    @Test
    void localisationDePowerShell() {
        assertEquals(Optional.of("C:\\Windows\\System32\\WindowsPowerShell\\v1.0\\powershell.exe"),
                WindowsPowerShell.locate(OperatingSystem.WINDOWS, Map.of("SystemRoot", "C:\\Windows"), p -> true));
        assertEquals(Optional.of(WindowsPowerShell.WSL_DEFAULT),
                WindowsPowerShell.locate(OperatingSystem.LINUX, Map.of("WSL_DISTRO_NAME", "Ubuntu"),
                        WindowsPowerShell.WSL_DEFAULT::equals));
        assertEquals(Optional.of("/mnt/c/WINDOWS/System32/WindowsPowerShell/v1.0/powershell.exe"),
                WindowsPowerShell.locate(OperatingSystem.LINUX,
                        Map.of("WSL_INTEROP", "/run/WSL/1", "PATH",
                                "/usr/bin:/mnt/c/WINDOWS/System32/WindowsPowerShell/v1.0/"),
                        p -> p.contains("WINDOWS")));
        assertEquals(Optional.empty(),
                WindowsPowerShell.locate(OperatingSystem.LINUX, Map.of("PATH", "/usr/bin"), p -> false));
        assertEquals(Optional.empty(), WindowsPowerShell.locate(OperatingSystem.MACOS, Map.of(), p -> true));
    }
}
