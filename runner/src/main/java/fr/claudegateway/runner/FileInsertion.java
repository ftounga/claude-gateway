package fr.claudegateway.runner;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * {@code insert_into_file} (F-311 / SF-311-02) : <b>insérer</b> du texte dans un fichier existant du projet, seulement
 * s'il est encore celui que la gateway a lu (empreinte SHA-256). Rien d'autre n'est possible par cette voie : ni
 * effacer, ni remplacer, ni créer. Outil interne à la gateway, qui écrit ainsi dans une fiche sans que personne ne
 * regarde ; d'où, à la différence des autres outils (F-73), un chemin tenu dans le dossier du projet.
 */
final class FileInsertion {

    static final String TOOL = "insert_into_file";
    /** Annoncée à la gateway : sans elle, l'outil n'est jamais appelé. */
    static final String CAPABILITY = "insert_cas";
    static final int MAX_INSERTS = 20;
    static final int MAX_INSERTED_BYTES = 16 * 1024;

    private record Insert(int at, byte[] bytes) {
    }

    private FileInsertion() {
    }

    static ToolOutcome run(PathResolver paths, String rawPath, JsonNode input) throws IOException {
        PathResolver.Resolved resolved = paths.resolve(rawPath);
        Path file = insideProject(paths.root(), resolved);
        String expected = input.path("expected_sha256").asText("");
        if (!expected.matches("[0-9a-f]{64}")) {
            throw new ToolException("invalid_input", "Empreinte attendue absente ou invalide.");
        }
        if (Files.size(file) > FileTools.MAX_READ_BYTES) {
            throw new ToolException("too_large", "Fichier trop volumineux : " + resolved.display());
        }
        byte[] before = Files.readAllBytes(file);
        requireUnchanged(before, expected, resolved);
        byte[] after = compose(before, inserts(input, before.length));

        Path temporary = Files.createTempFile(file.getParent(), ".cg-", ".tmp");
        try {
            Files.write(temporary, after);
            if (Files.getFileAttributeView(file, PosixFileAttributeView.class) != null) {
                Files.setPosixFilePermissions(temporary, Files.getPosixFilePermissions(file));
            }
            // Relu au dernier moment : ce qui a changé pendant la composition l'emporte.
            requireUnchanged(Files.readAllBytes(file), expected, resolved);
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                throw new ToolException("io_error", "Écriture sûre impossible ici : " + resolved.display());
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
        return ToolOutcome.ok(sha256(after), false, after.length);
    }

    /** Un fichier régulier, sans lien symbolique, dont l'emplacement réel est sous celui du projet. */
    private static Path insideProject(Path root, PathResolver.Resolved resolved) throws IOException {
        Path file = resolved.path();
        if (!file.startsWith(root) || Path.of(resolved.display()).isAbsolute() || resolved.display().startsWith("~")
                || List.of(resolved.display().split("/")).contains("..")) {
            throw new ToolException("invalid_input", "Chemin hors du projet : " + resolved.display());
        }
        if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new ToolException("not_found", "Fichier introuvable : " + resolved.display());
        }
        if (Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new ToolException("is_directory", "Le chemin est un dossier : " + resolved.display());
        }
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new ToolException("not_a_file", "Le chemin n'est pas un fichier : " + resolved.display());
        }
        if (!file.toRealPath().startsWith(root.toRealPath())) {
            throw new ToolException("invalid_input", "Chemin hors du projet : " + resolved.display());
        }
        return file;
    }

    private static List<Insert> inserts(JsonNode input, int size) {
        JsonNode asked = input.path("inserts");
        if (!asked.isArray() || asked.isEmpty() || asked.size() > MAX_INSERTS) {
            throw new ToolException("invalid_input", "Entre 1 et " + MAX_INSERTS + " insertions attendues.");
        }
        List<Insert> inserts = new ArrayList<>();
        int total = 0;
        for (JsonNode one : asked) {
            byte[] bytes;
            try {
                bytes = Base64.getDecoder().decode(one.path("content").asText(""));
            } catch (IllegalArgumentException e) {
                throw new ToolException("invalid_input", "Contenu Base64 invalide.");
            }
            int at = one.path("at").asInt(-1);
            total += bytes.length;
            if (at < 0 || at > size || bytes.length == 0 || total > MAX_INSERTED_BYTES) {
                throw new ToolException("invalid_input", "Insertion hors bornes.");
            }
            inserts.add(new Insert(at, bytes));
        }
        inserts.sort(Comparator.comparingInt(Insert::at)); // tri stable : l'ordre donné vaut à position égale
        return inserts;
    }

    private static byte[] compose(byte[] before, List<Insert> inserts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(before.length + MAX_INSERTED_BYTES);
        int done = 0;
        for (Insert insert : inserts) {
            out.write(before, done, insert.at() - done);
            out.writeBytes(insert.bytes());
            done = insert.at();
        }
        out.write(before, done, before.length - done);
        return out.toByteArray();
    }

    private static void requireUnchanged(byte[] bytes, String expected, PathResolver.Resolved resolved) {
        if (!sha256(bytes).equals(expected)) {
            throw new ToolException("conflict", "Le fichier a changé depuis sa lecture : " + resolved.display());
        }
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
