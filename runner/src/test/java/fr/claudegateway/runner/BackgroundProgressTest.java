package fr.claudegateway.runner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import fr.claudegateway.runner.progress.TrackedProcess;

/**
 * Le suivi des commandes de fond (F-293 / SF-293-02) : suivies même muettes, lignes CG_PROGRESS lues sur la sortie,
 * appel d'outil retenu, et {@code CG_PROGRESS_DIR} posé dans l'environnement de toute commande.
 */
@DisabledOnOs(OS.WINDOWS)
class BackgroundProgressTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ShellElection POSIX_SHELL =
            ShellElection.elect(OperatingSystem.LINUX, System.getenv(), Files::isExecutable);

    @TempDir
    Path root;
    @TempDir
    Path progressRoot;

    @BeforeEach
    void setUp() {
        System.setProperty("cg.progress.root", progressRoot.toString());
    }

    @AfterEach
    void tearDown() {
        System.clearProperty("cg.progress.root");
    }

    private static ToolContext call(String id) {
        return call(id, new StringBuilder());
    }

    private static ToolContext call(String id, StringBuilder sink) {
        return new ToolContext() {
            @Override
            public void stream(String stream, String chunk) {
                sink.append(chunk);
            }

            @Override
            public long timeoutMs() {
                return 30_000;
            }

            @Override
            public boolean cancelled() {
                return false;
            }

            @Override
            public String callId() {
                return id;
            }
        };
    }

    private static ObjectNode background(String command) {
        return MAPPER.createObjectNode().put("command", command).put("background", true);
    }

    @Test
    void commandeMuetteSuivieAMinima() throws Exception {
        BackgroundShells registry = new BackgroundShells();
        BashTool tool = new BashTool(new PathResolver(root), true, POSIX_SHELL, registry);
        assertTrue(tool.run(background("echo une; echo deux; exit 3"), call("toolu_x")).ok());
        Thread.sleep(700);
        TrackedProcess p = registry.tracked().get(0);
        assertEquals("BACKGROUND", p.source());
        assertEquals("FAILED", p.state());
        assertEquals(3, p.exitCode());
        assertEquals("toolu_x", p.callId());
        assertEquals(List.of("une", "deux"), p.tail());
        assertNotNull(p.endedAt());
        assertTrue(p.name().startsWith("echo une"));
    }

    @Test
    void lignesCgProgressLuesSurLaSortie() throws Exception {
        BackgroundShells registry = new BackgroundShells();
        BashTool tool = new BashTool(new PathResolver(root), true, POSIX_SHELL, registry);
        tool.run(background("echo 'CG_PROGRESS {\"name\":\"Migration\",\"total\":4}'; "
                + "echo 'CG_PROGRESS {\"done\":3,\"step\":\"tables\"}'; echo fin; sleep 5"), call("toolu_y"));
        Thread.sleep(700);
        TrackedProcess p = registry.tracked().get(0);
        assertEquals("RUNNING", p.state());
        assertEquals("Migration", p.name());
        assertEquals(3.0, p.progress().done());
        assertEquals(4.0, p.progress().total());
        assertEquals("tables", p.progress().step());
        assertEquals(List.of("fin"), p.tail(), "les lignes de convention ne polluent pas la fin de sortie");
        assertNull(p.endedAt());
        tool.killOf(MAPPER.createObjectNode().put("shell_id", "bash_1"));
        assertEquals("KILLED", registry.tracked().get(0).state());
    }

    @Test
    void cgProgressDirPoseDansLEnvironnement() throws Exception {
        BashTool tool = new BashTool(new PathResolver(root), true, POSIX_SHELL, new BackgroundShells());
        StringBuilder out = new StringBuilder();
        ToolOutcome outcome = tool.run(MAPPER.createObjectNode().put("command", "echo \"$CG_PROGRESS_DIR\""),
                call("toolu_z", out));
        assertTrue(outcome.ok(), outcome.errorMessage());
        assertEquals(progressRoot.resolve("toolu_z").toString(), out.toString().strip());

        StringBuilder none = new StringBuilder();
        tool.run(MAPPER.createObjectNode().put("command", "echo \"$CG_PROGRESS_DIR\""), call(null, none));
        assertEquals(progressRoot.toString(), none.toString().strip(), "hors appel : la racine");
    }
}
