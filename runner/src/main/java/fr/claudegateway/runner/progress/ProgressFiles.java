package fr.claudegateway.runner.progress;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongPredicate;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * <b>Les fichiers de progression du poste</b> (F-293 / SF-293-02) : {@code <racine>/*.jsonl} (lancés à la main) et
 * {@code <racine>/<appel>/*.jsonl} (lancés par l'agent). Lit chaque fichier par la fin (64 Ko), en déduit l'état, et
 * fait le ménage des vieux fichiers. Ne lève jamais : un fichier illisible est ignoré.
 */
public final class ProgressFiles {

    static final String EXTENSION = ".jsonl";
    static final int READ_TAIL_BYTES = 64 * 1024;
    static final int LOG_TAIL_BYTES = 16 * 1024;
    static final int TAIL_LINES = 8;
    /** Un pid mort depuis plus longtemps que ça, sans fin déclarée : le process est perdu. */
    static final Duration LOST_AFTER = Duration.ofMinutes(2);
    /** Ce qu'on montre d'un fichier fini, ou d'un fichier en cours muet. */
    static final Duration VISIBLE = Duration.ofHours(24);
    static final Duration DELETE_ENDED_AFTER = Duration.ofDays(7);
    static final Duration DELETE_ANY_AFTER = Duration.ofDays(30);
    static final Duration DELETE_EMPTY_DIR_AFTER = Duration.ofDays(1);

    private final Path root;
    private final Supplier<Instant> clock;
    private final LongPredicate alive;
    /** Première vue d'un fichier, pour dater un début quand le système de fichiers ne sait pas. */
    private final Map<String, Instant> firstSeen = new ConcurrentHashMap<>();

    public ProgressFiles(Path root, Supplier<Instant> clock, LongPredicate alive) {
        this.root = root;
        this.clock = clock == null ? Instant::now : clock;
        this.alive = alive == null ? ProgressFiles::pidAlive : alive;
    }

    /** Le montage réel : racine du poste, horloge système, process du système. */
    public static ProgressFiles forRuntime() {
        return new ProgressFiles(ProgressPaths.root(), Instant::now, ProgressFiles::pidAlive);
    }

    /** Vivant ? Un pid inconnu du système (ou d'un autre espace, Git Bash) vaut mort. */
    static boolean pidAlive(long pid) {
        try {
            return ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false);
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Les process des fichiers, à montrer maintenant. */
    public List<TrackedProcess> scan() {
        List<TrackedProcess> out = new ArrayList<>();
        if (!Files.isDirectory(root)) {
            return out;
        }
        Instant now = clock.get();
        try (Stream<Path> entries = Files.list(root)) {
            for (Path entry : (Iterable<Path>) entries::iterator) {
                if (Files.isDirectory(entry)) {
                    String callId = entry.getFileName().toString();
                    if (!ProgressPaths.validCallId(callId)) {
                        continue;
                    }
                    try (Stream<Path> files = Files.list(entry)) {
                        for (Path file : (Iterable<Path>) files::iterator) {
                            read(file, callId, now).ifPresent(out::add);
                        }
                    } catch (IOException | RuntimeException e) {
                        // Dossier illisible : ignoré.
                    }
                } else {
                    read(entry, null, now).ifPresent(out::add);
                }
            }
        } catch (IOException | RuntimeException e) {
            return out;
        }
        // La mémoire des débuts ne garde que les fichiers encore montrés : elle ne grossit pas.
        firstSeen.keySet().retainAll(out.stream().map(TrackedProcess::key).toList());
        return out;
    }

    Optional<TrackedProcess> read(Path file, String callId, Instant now) {
        String fileName = file.getFileName().toString();
        if (!fileName.endsWith(EXTENSION) || !Files.isRegularFile(file)) {
            return Optional.empty();
        }
        BasicFileAttributes attrs;
        String content;
        try {
            attrs = Files.readAttributes(file, BasicFileAttributes.class);
            content = readTail(file, READ_TAIL_BYTES);
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
        Instant modified = attrs.lastModifiedTime().toInstant();
        String base = sanitize(fileName.substring(0, fileName.length() - EXTENSION.length()));
        String key = "file:" + (callId == null ? "-" : callId) + "/" + base;
        // Le début est fixé à la première vue : la date de création si le système de fichiers la connaît (sinon elle
        // vaut la dernière écriture), jamais une date qui bougerait d'un relevé à l'autre.
        Instant created = attrs.creationTime().toInstant();
        Instant started = firstSeen.computeIfAbsent(key, k -> min(min(created, modified), now));

        ProgressState p = ProgressConvention.parseContent(content);
        Duration silent = Duration.between(modified, now);
        String state;
        Instant ended = null;
        String message = null;
        if ("done".equals(p.state())) {
            state = "DONE";
            ended = modified;
        } else if ("failed".equals(p.state())) {
            state = "FAILED";
            ended = modified;
        } else if (p.pid() != null && silent.compareTo(LOST_AFTER) > 0 && !alive.test(p.pid())) {
            state = "LOST";
            ended = modified;
            message = "Arrêté sans dire sa fin (process " + p.pid() + " introuvable).";
        } else {
            state = "RUNNING";
        }
        if (silent.compareTo(VISIBLE) > 0) {
            // Fini depuis longtemps, ou muet depuis plus d'un jour : plus rien à montrer. La gateway passera un
            // muet en « perdu de vue » à l'instantané suivant.
            return Optional.empty();
        }
        if (message != null) {
            p = p.merge(new ProgressState(null, null, null, null, null, message, null, null, null, null));
        }
        List<String> tail = p.log() == null ? List.of() : logTail(p.log());
        String name = p.name() != null ? p.name() : base;
        return Optional.of(new TrackedProcess(key, "FILE", name, callId, state, p, null, started, modified,
                ended, tail));
    }

    /** Ménage : fichiers finis depuis 7 jours, tout fichier de plus de 30 jours, dossiers d'appel vides. */
    public void clean() {
        if (!Files.isDirectory(root)) {
            return;
        }
        Instant now = clock.get();
        try (Stream<Path> entries = Files.list(root)) {
            for (Path entry : (Iterable<Path>) entries::iterator) {
                if (Files.isDirectory(entry)) {
                    try (Stream<Path> files = Files.list(entry)) {
                        for (Path file : (Iterable<Path>) files::iterator) {
                            cleanFile(file, now);
                        }
                    } catch (IOException | RuntimeException e) {
                        continue;
                    }
                    deleteIfEmptyAndOld(entry, now);
                } else {
                    cleanFile(entry, now);
                }
            }
        } catch (IOException | RuntimeException e) {
            // Ménage best-effort.
        }
    }

    private void cleanFile(Path file, Instant now) {
        if (!file.getFileName().toString().endsWith(EXTENSION)) {
            return;
        }
        try {
            Instant modified = Files.getLastModifiedTime(file).toInstant();
            Duration age = Duration.between(modified, now);
            boolean old = age.compareTo(DELETE_ANY_AFTER) > 0;
            if (!old && age.compareTo(DELETE_ENDED_AFTER) > 0) {
                old = ProgressConvention.parseContent(readTail(file, READ_TAIL_BYTES)).ended();
            }
            if (old) {
                Files.deleteIfExists(file);
            }
        } catch (IOException | RuntimeException e) {
            // Best-effort.
        }
    }

    private static void deleteIfEmptyAndOld(Path dir, Instant now) {
        try (Stream<Path> files = Files.list(dir)) {
            if (files.findAny().isPresent()) {
                return;
            }
        } catch (IOException | RuntimeException e) {
            return;
        }
        try {
            Instant modified = Files.getLastModifiedTime(dir).toInstant();
            if (Duration.between(modified, now).compareTo(DELETE_EMPTY_DIR_AFTER) > 0) {
                Files.deleteIfExists(dir);
            }
        } catch (IOException | RuntimeException e) {
            // Best-effort.
        }
    }

    /** Les dernières lignes non vides d'un journal déclaré ({@code log}). */
    static List<String> logTail(String path) {
        try {
            Path log = Path.of(path);
            if (!Files.isRegularFile(log)) {
                return List.of();
            }
            return lastLines(readTail(log, LOG_TAIL_BYTES), TAIL_LINES);
        } catch (IOException | RuntimeException e) {
            return List.of();
        }
    }

    /** Les {@code n} dernières lignes non vides, séquences d'échappement retirées. */
    public static List<String> lastLines(String text, int n) {
        if (text == null || text.isEmpty()) {
            return List.of();
        }
        String[] lines = text.split("\r?\n|\r");
        List<String> out = new ArrayList<>();
        for (int i = lines.length - 1; i >= 0 && out.size() < n; i--) {
            String line = stripAnsi(lines[i]).strip();
            if (!line.isEmpty() && !line.startsWith(ProgressConvention.PREFIX)) {
                out.add(0, line.length() <= 240 ? line : line.substring(0, 240));
            }
        }
        return out;
    }

    /** Retire les séquences ANSI/OSC (couleurs, barres) d'une ligne. */
    public static String stripAnsi(String line) {
        return line.replaceAll("\u001B\\][^\u0007\u001B]*(\u0007|\u001B\\\\)", "")
                .replaceAll("\u001B\\[[0-9;?]*[ -/]*[@-~]", "")
                .replaceAll("[\\p{Cntrl}&&[^\\t]]", "");
    }

    /** Les {@code max} derniers octets d'un fichier, en UTF-8 ; une première ligne coupée est écartée. */
    static String readTail(Path file, int max) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r")) {
            long length = raf.length();
            long start = Math.max(0, length - max);
            byte[] buf = new byte[(int) (length - start)];
            raf.seek(start);
            raf.readFully(buf);
            String text = new String(buf, StandardCharsets.UTF_8);
            if (start > 0) {
                int nl = text.indexOf('\n');
                text = nl < 0 ? "" : text.substring(nl + 1);
            }
            return text;
        }
    }

    static String sanitize(String name) {
        String s = name.replaceAll("[^A-Za-z0-9._-]", "_");
        if (s.isEmpty()) {
            s = "process";
        }
        return s.length() <= 80 ? s : s.substring(0, 80);
    }

    private static Instant min(Instant a, Instant b) {
        return a.isBefore(b) ? a : b;
    }
}
