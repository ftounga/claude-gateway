package fr.claudegateway.runner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Base64;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** F-311 / SF-311-02 — insérer sans jamais écraser, ni sortir du projet. */
class FileInsertionTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path base;

    private Path root;
    private FileTools tools;

    @BeforeEach
    void setUp() throws IOException {
        root = Files.createDirectory(base.resolve("projet"));
        tools = new FileTools(new PathResolver(root));
    }

    @Test
    void insereAuxPositionsDonneesEtGardeTousLesOctets() throws IOException {
        byte[] before = "\uFEFFé un\r\ndeux\r\n".getBytes(StandardCharsets.UTF_8);
        Path file = Files.write(root.resolve("STATE.md"), before);
        int endOfFirst = "\uFEFFé un".getBytes(StandardCharsets.UTF_8).length;

        ToolOutcome outcome = insert("STATE.md", sha(before), before.length, "trois\r\n", endOfFirst, " (a)",
                endOfFirst, " (b)");

        assertTrue(outcome.ok(), outcome.errorMessage());
        assertEquals("\uFEFFé un (a) (b)\r\ndeux\r\ntrois\r\n", Files.readString(file));
        assertEquals(sha(Files.readAllBytes(file)), outcome.content());
        assertOnlyFile("STATE.md");
    }

    @Test
    void unFichierModifieDepuisSaLectureResteIntact() throws IOException {
        Path file = Files.writeString(root.resolve("STATE.md"), "nouveau");

        assertEquals("conflict", insert("STATE.md", sha("ancien".getBytes()), 0, "x").errorCode());

        assertEquals("nouveau", Files.readString(file));
        assertOnlyFile("STATE.md");
    }

    @Test
    void neSortJamaisDuProjet() throws IOException {
        byte[] before = "secret".getBytes();
        Path outside = Files.write(base.resolve("autre.md"), before);
        Files.createDirectory(root.resolve("sous"));

        for (String path : new String[] {"../autre.md", outside.toString(), "sous/../../autre.md", "~/autre.md"}) {
            assertEquals("invalid_input", insert(path, sha(before), 0, "x").errorCode(), path);
        }
        assertEquals("secret", Files.readString(outside));
    }

    @Test
    void refuseLesLiensSymboliques() throws IOException {
        byte[] before = "secret".getBytes();
        Path outside = Files.createDirectory(base.resolve("autre"));
        Files.write(outside.resolve("STATE.md"), before);
        try {
            Files.createSymbolicLink(root.resolve("STATE.md"), outside.resolve("STATE.md"));
            Files.createSymbolicLink(root.resolve("dossier"), outside);
        } catch (IOException | UnsupportedOperationException e) {
            assumeTrue(false, "liens symboliques indisponibles");
        }

        assertEquals("not_a_file", insert("STATE.md", sha(before), 0, "x").errorCode());
        assertEquals("invalid_input", insert("dossier/STATE.md", sha(before), 0, "x").errorCode());
        assertEquals("secret", Files.readString(outside.resolve("STATE.md")));
    }

    @Test
    void neCreeRienEtRefuseLesBornesDepassees() throws IOException {
        byte[] before = "abc".getBytes();
        Path file = Files.write(root.resolve("STATE.md"), before);
        Files.createDirectory(root.resolve("dossier"));

        assertEquals("not_found", insert("absent.md", sha(before), 0, "x").errorCode());
        assertEquals("is_directory", insert("dossier", sha(before), 0, "x").errorCode());
        assertEquals("invalid_input", insert("STATE.md", "", 0, "x").errorCode());
        assertEquals("invalid_input", insert("STATE.md", sha(before)).errorCode());
        assertEquals("invalid_input", insert("STATE.md", sha(before), 4, "x").errorCode());
        assertEquals("invalid_input", insert("STATE.md", sha(before), -1, "x").errorCode());
        assertEquals("invalid_input", insert("STATE.md", sha(before), 0, "").errorCode());
        assertEquals("invalid_input", insert("STATE.md", sha(before), 0,
                "x".repeat(FileInsertion.MAX_INSERTED_BYTES + 1)).errorCode());
        assertEquals("abc", Files.readString(file));
    }

    @Test
    void gardeLesDroitsDuFichier() throws IOException {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        byte[] before = "abc".getBytes();
        Path file = Files.write(root.resolve("STATE.md"), before);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"));

        assertTrue(insert("STATE.md", sha(before), 3, "d").ok());

        assertEquals("rw-r--r--", PosixFilePermissions.toString(Files.getPosixFilePermissions(file)));
    }

    private void assertOnlyFile(String name) throws IOException {
        try (var files = Files.list(root)) {
            assertEquals(java.util.List.of(name), files.map(p -> p.getFileName().toString()).toList());
        }
    }

    private static String sha(byte[] bytes) {
        return FileInsertion.sha256(bytes);
    }

    /** {@code inserts} : position, texte, position, texte… */
    private ToolOutcome insert(String path, String sha, Object... inserts) {
        ObjectNode input = MAPPER.createObjectNode().put("path", path).put("expected_sha256", sha);
        var list = input.putArray("inserts");
        for (int i = 0; i < inserts.length; i += 2) {
            list.addObject().put("at", (int) inserts[i]).put("content", Base64.getEncoder()
                    .encodeToString(((String) inserts[i + 1]).getBytes(StandardCharsets.UTF_8)));
        }
        return tools.execute(FileInsertion.TOOL, input);
    }
}
