package fr.claudegateway.runner.video;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * <b>Un travail d'extraction d'images</b> (F-190 / SF-190-01) : son état, ses images, ses manques.
 *
 * <p>Il est écrit dans {@code job.json}, <b>à côté de ses images</b> : un runner redémarré le relit,
 * et redemander la même vidéo rend ce qui a déjà été fait au lieu de tout recommencer.</p>
 */
public final class VideoJob {

    static final String FILE_NAME = "job.json";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Au-delà, la fin d'une longue transcription se lit dans son fichier. */
    static final int MAX_SPEECH_CHARS = 20_000;

    /** Les étapes, dans l'ordre. Le libellé est ce que l'utilisateur lit dans le flux. */
    public enum Phase {
        OUTILLAGE("Préparation de ffmpeg"),
        EXTRACTION("Extraction des images"),
        TRI("Tri des images"),
        PLANCHES("Composition des planches"),
        SON("Lecture du son"),
        TERMINE("Terminé"),
        ECHOUE("Échec");

        private final String label;

        Phase(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }

        public boolean isOver() {
            return this == TERMINE || this == ECHOUE;
        }
    }

    /** Une image retenue : son instant dans la vidéo et son chemin, tel que {@code read_file} le lit. */
    public record Frame(double offsetSeconds, String path, String said) {

        public Frame(double offsetSeconds, String path) {
            this(offsetSeconds, path, "");
        }

        public Frame {
            said = said == null ? "" : said;
        }

        public String at() {
            return clock(offsetSeconds);
        }
    }

    /** Une case de planche : son numéro (1 à 16), son instant, l'image en pleine taille. */
    public record Cell(int index, double offsetSeconds, String framePath, String said) {

        public Cell(int index, double offsetSeconds, String framePath) {
            this(index, offsetSeconds, framePath, "");
        }

        public Cell {
            said = said == null ? "" : said;
        }

        public String at() {
            return clock(offsetSeconds);
        }
    }

    /** Une planche contact (SF-190-02) et ses cases, dans l'ordre de lecture. */
    public record Sheet(String path, List<Cell> cells) {

        public Sheet {
            cells = cells == null ? List.of() : List.copyOf(cells);
        }
    }

    private final String id;
    private final String video;
    private final String mode;
    private final Path dir;
    private Phase phase = Phase.OUTILLAGE;
    private Instant startedAt = Instant.now();
    private Instant finishedAt;
    private int examined;
    private final List<Frame> frames = new ArrayList<>();
    private final List<String> gaps = new ArrayList<>();
    private final List<Sheet> sheets = new ArrayList<>();
    private String transcript = "";
    /** F-309 : le fichier ne portait que du son ; {@code speech} est ce qui y est dit, horodaté. */
    private boolean audio;
    private int replies;
    private String speech = "";
    private String failure = "";
    private String remedy = "";

    VideoJob(String id, String video, String mode, Path dir) {
        this.id = id;
        this.video = video;
        this.mode = mode;
        this.dir = dir;
    }

    public synchronized String id() {
        return id;
    }

    public synchronized String video() {
        return video;
    }

    public synchronized String mode() {
        return mode;
    }

    public synchronized Path dir() {
        return dir;
    }

    public synchronized Phase phase() {
        return phase;
    }

    public synchronized boolean isOver() {
        return phase.isOver();
    }

    public synchronized int examined() {
        return examined;
    }

    public synchronized List<Frame> frames() {
        return List.copyOf(frames);
    }

    public synchronized List<Sheet> sheets() {
        return List.copyOf(sheets);
    }

    public synchronized List<String> gaps() {
        return List.copyOf(gaps);
    }

    /** Chemin de la transcription complète (fournie ou produite), ou vide. */
    public synchronized String transcript() {
        return transcript;
    }

    public synchronized String failure() {
        return failure;
    }

    public synchronized String remedy() {
        return remedy;
    }

    synchronized void phase(Phase next) {
        this.phase = next;
        if (next.isOver()) {
            this.finishedAt = Instant.now();
        }
    }

    synchronized void harvested(int examinedCount, List<Frame> kept, List<String> missing) {
        this.examined = examinedCount;
        this.frames.clear();
        this.frames.addAll(kept);
        this.gaps.clear();
        this.gaps.addAll(missing);
    }

    synchronized void composed(List<Sheet> composed, List<String> missing) {
        this.sheets.clear();
        this.sheets.addAll(composed);
        this.gaps.addAll(missing);
    }

    /**
     * Le son aligné (SF-190-03) : ce qui se disait pendant chaque image, par chemin d'image.
     */
    synchronized void heard(java.util.Map<String, String> saidByFrame, String transcriptPath,
            List<String> missing) {
        this.transcript = transcriptPath == null ? "" : transcriptPath;
        List<Frame> withSound = new ArrayList<>();
        for (Frame frame : frames) {
            withSound.add(new Frame(frame.offsetSeconds(), frame.path(),
                    saidByFrame.getOrDefault(frame.path(), "")));
        }
        frames.clear();
        frames.addAll(withSound);
        List<Sheet> sheetsWithSound = new ArrayList<>();
        for (Sheet sheet : sheets) {
            List<Cell> cells = new ArrayList<>();
            for (Cell cell : sheet.cells()) {
                cells.add(new Cell(cell.index(), cell.offsetSeconds(), cell.framePath(),
                        saidByFrame.getOrDefault(cell.framePath(), "")));
            }
            sheetsWithSound.add(new Sheet(sheet.path(), cells));
        }
        sheets.clear();
        sheets.addAll(sheetsWithSound);
        gaps.addAll(missing);
    }

    /** Le son d'un fichier sans image (F-309) : ses répliques horodatées, coupées si elles sont trop longues. */
    synchronized void listened(List<TimedTranscript.Line> lines, String transcriptPath) {
        this.audio = true;
        this.replies = lines.size();
        this.transcript = transcriptPath == null ? "" : transcriptPath;
        StringBuilder text = new StringBuilder();
        int shown = 0;
        for (TimedTranscript.Line line : lines) {
            if (text.length() > MAX_SPEECH_CHARS) {
                text.append("… ").append(lines.size() - shown).append(" réplique(s) de plus : lis la suite avec "
                        + "read_file (").append(transcript).append(")\n");
                break;
            }
            text.append('[').append(clock(line.offsetSeconds())).append("] ").append(line.text()).append('\n');
            shown++;
        }
        this.speech = text.toString();
    }

    public synchronized boolean audio() {
        return audio;
    }

    public synchronized String speech() {
        return speech;
    }

    synchronized void failed(String why, String how) {
        this.failure = why == null ? "" : why;
        this.remedy = how == null ? "" : how;
        phase(Phase.ECHOUE);
    }

    /** Une phrase d'état, pour le flux de l'outil. */
    public synchronized String describe() {
        return switch (phase) {
            case TERMINE -> audio ? "Audio transcrit : " + replies + " réplique" + plural(replies) + "."
                    : frames.size() + " image" + plural(frames.size()) + " retenue"
                    + plural(frames.size()) + " sur " + examined + " extraite" + plural(examined)
                    + ".";
            case ECHOUE -> "Échec : " + failure + (remedy.isBlank() ? "" : " — " + remedy);
            default -> phase.label() + "…";
        };
    }

    // ------------------------------------------------------------------ persistance

    synchronized void save() {
        ObjectNode root = MAPPER.createObjectNode();
        root.put("id", id);
        root.put("video", video);
        root.put("mode", mode);
        root.put("phase", phase.name());
        root.put("startedAt", startedAt.toString());
        if (finishedAt != null) {
            root.put("finishedAt", finishedAt.toString());
        }
        root.put("examined", examined);
        ArrayNode list = root.putArray("frames");
        for (Frame frame : frames) {
            list.addObject().put("offsetSeconds", frame.offsetSeconds()).put("path", frame.path())
                    .put("said", frame.said());
        }
        ArrayNode planches = root.putArray("sheets");
        for (Sheet sheet : sheets) {
            ObjectNode node = planches.addObject().put("path", sheet.path());
            ArrayNode cellNodes = node.putArray("cells");
            for (Cell cell : sheet.cells()) {
                cellNodes.addObject().put("index", cell.index())
                        .put("offsetSeconds", cell.offsetSeconds()).put("framePath", cell.framePath())
                        .put("said", cell.said());
            }
        }
        ArrayNode missing = root.putArray("gaps");
        gaps.forEach(missing::add);
        root.put("transcript", transcript);
        root.put("audio", audio);
        root.put("replies", replies);
        root.put("speech", speech);
        root.put("failure", failure);
        root.put("remedy", remedy);
        try {
            Files.createDirectories(dir);
            Path temp = dir.resolve(FILE_NAME + ".tmp");
            MAPPER.writerWithDefaultPrettyPrinter().writeValue(temp.toFile(), root);
            Files.move(temp, dir.resolve(FILE_NAME), StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            // L'état en mémoire reste juste ; seule la reprise après redémarrage est perdue.
        }
    }

    /**
     * Relit le travail écrit dans ce dossier. Un travail resté « en cours » sur le disque a été
     * interrompu par un arrêt du runner : il est rendu en échec, avec le moyen de le relancer —
     * jamais comme s'il tournait encore.
     */
    static Optional<VideoJob> load(Path dir) {
        Path file = dir.resolve(FILE_NAME);
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            JsonNode root = MAPPER.readTree(file.toFile());
            VideoJob job = new VideoJob(root.path("id").asText(), root.path("video").asText(),
                    root.path("mode").asText(), dir);
            job.startedAt = parseInstant(root.path("startedAt").asText(null), Instant.now());
            job.finishedAt = parseInstant(root.path("finishedAt").asText(null), null);
            job.examined = root.path("examined").asInt();
            for (JsonNode frame : root.path("frames")) {
                job.frames.add(new Frame(frame.path("offsetSeconds").asDouble(),
                        frame.path("path").asText(), frame.path("said").asText("")));
            }
            for (JsonNode sheet : root.path("sheets")) {
                List<Cell> cells = new ArrayList<>();
                for (JsonNode cell : sheet.path("cells")) {
                    cells.add(new Cell(cell.path("index").asInt(),
                            cell.path("offsetSeconds").asDouble(), cell.path("framePath").asText(),
                            cell.path("said").asText("")));
                }
                job.sheets.add(new Sheet(sheet.path("path").asText(), cells));
            }
            for (JsonNode gap : root.path("gaps")) {
                job.gaps.add(gap.asText());
            }
            job.transcript = root.path("transcript").asText("");
            job.audio = root.path("audio").asBoolean(false);
            job.replies = root.path("replies").asInt();
            job.speech = root.path("speech").asText("");
            job.failure = root.path("failure").asText("");
            job.remedy = root.path("remedy").asText("");
            Phase stored = parsePhase(root.path("phase").asText());
            if (stored.isOver()) {
                job.phase = stored;
            } else {
                job.failed("le runner s'est arrêté pendant ce travail",
                        "relance video_images avec restart à true");
            }
            return Optional.of(job);
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }

    private static Phase parsePhase(String name) {
        try {
            return Phase.valueOf(name);
        } catch (IllegalArgumentException | NullPointerException e) {
            return Phase.ECHOUE;
        }
    }

    private static Instant parseInstant(String value, Instant fallback) {
        try {
            return value == null ? fallback : Instant.parse(value);
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    /** {@code HH:MM:SS} d'un instant en secondes. */
    static String clock(double seconds) {
        long total = Math.max(0L, Math.round(Math.floor(seconds)));
        return String.format(Locale.ROOT, "%02d:%02d:%02d", total / 3600, (total % 3600) / 60,
                total % 60);
    }

    private static String plural(int count) {
        return count > 1 ? "s" : "";
    }
}
