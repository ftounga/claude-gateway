package fr.claudegateway.runner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;

import fr.claudegateway.runner.progress.ProgressFiles;
import fr.claudegateway.runner.progress.TrackedProcess;

/**
 * <b>En vrai</b> (F-293 / SF-293-02) : les deux scripts de démonstration — bash et Python — publient leur progression
 * selon la convention, lancés comme l'agent les lance réellement : {@code nohup … &} dans un bash synchrone (le cas
 * de l'audit AWS du 08/12), et {@code run_in_background}. Le runner les voit avancer puis finir, sous l'appel qui les
 * a lancés.
 */
@DisabledOnOs(OS.WINDOWS)
class ProgressDemoScriptsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ShellElection POSIX_SHELL =
            ShellElection.elect(OperatingSystem.LINUX, System.getenv(), Files::isExecutable);
    private static final Path DEMOS = Path.of("src/test/resources/progress").toAbsolutePath();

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

    private ToolContext call(String id) {
        return new ToolContext() {
            @Override
            public void stream(String stream, String chunk) {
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

    private Optional<TrackedProcess> find(String key) {
        return new ProgressFiles(progressRoot, Instant::now, pid -> ProcessHandle.of(pid).isPresent()).scan().stream()
                .filter(p -> p.key().equals(key)).findFirst();
    }

    private TrackedProcess await(String key, String state) throws Exception {
        long deadline = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < deadline) {
            Optional<TrackedProcess> p = find(key);
            if (p.isPresent() && state.equals(p.get().state())) {
                return p.get();
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Jamais vu " + key + " en " + state + " : " + find(key));
    }

    @Test
    void scriptBashLanceEnNohupPublieSaProgression() throws Exception {
        BashTool tool = new BashTool(new PathResolver(root), true, POSIX_SHELL, new BackgroundShells());
        String script = DEMOS.resolve("demo-audit.sh").toString();
        ToolOutcome launched = tool.run(MAPPER.createObjectNode().put("command",
                "nohup bash '" + script + "' 5 0.4 > /dev/null 2>&1 &"), call("toolu_bash_demo"));
        assertTrue(launched.ok(), launched.errorMessage());

        TrackedProcess running = await("file:toolu_bash_demo/demo-audit", "RUNNING");
        assertEquals("Audit de démonstration", running.name());
        assertEquals("toolu_bash_demo", running.callId());
        assertEquals(5.0, running.progress().total());
        assertEquals("comptes", running.progress().unit());

        TrackedProcess done = await("file:toolu_bash_demo/demo-audit", "DONE");
        assertEquals(5.0, done.progress().done());
        assertEquals("5 comptes audités", done.progress().msg());
    }

    @Test
    void scriptPythonEnArrierePlanPublieSonEchec() throws Exception {
        Assumptions.assumeTrue(Files.isExecutable(Path.of("/usr/bin/python3")), "python3 absent");
        BashTool tool = new BashTool(new PathResolver(root), true, POSIX_SHELL, new BackgroundShells());
        String script = DEMOS.resolve("demo_collecte.py").toString();
        ToolOutcome launched = tool.run(MAPPER.createObjectNode().put("command",
                "python3 '" + script + "' 5 0.3 3").put("background", true), call("toolu_py_demo"));
        assertTrue(launched.ok(), launched.errorMessage());

        TrackedProcess running = await("file:toolu_py_demo/demo-collecte", "RUNNING");
        assertEquals("Collecte de démonstration", running.name());

        TrackedProcess failed = await("file:toolu_py_demo/demo-collecte", "FAILED");
        assertEquals("lot 3 illisible", failed.progress().msg());
        assertEquals(2.0, failed.progress().done());

        // La commande de fond elle-même est suivie aussi, même sans rien publier sur sa sortie.
        List<TrackedProcess> background = BackgroundShells.trackedAll().stream()
                .filter(p -> "toolu_py_demo".equals(p.callId())).toList();
        assertEquals(1, background.size());
        assertTrue(background.get(0).tail().contains("lot 2 collecté"), background.get(0).tail().toString());
    }

    @Test
    void scriptPythonQuiVaAuBout() throws Exception {
        Assumptions.assumeTrue(Files.isExecutable(Path.of("/usr/bin/python3")), "python3 absent");
        BashTool tool = new BashTool(new PathResolver(root), true, POSIX_SHELL, new BackgroundShells());
        tool.run(MAPPER.createObjectNode().put("command",
                "python3 '" + DEMOS.resolve("demo_collecte.py") + "' 3 0.1"), call("toolu_py_ok"));
        TrackedProcess done = await("file:toolu_py_ok/demo-collecte", "DONE");
        assertEquals(3.0, done.progress().done());
        assertEquals(0, done.progress().exit());
    }
}
