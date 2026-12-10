package fr.claudegateway.runner.progress;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Un process suivi, tel qu'il part dans l'instantané {@code POST /runner/processes} (F-293 / SF-293-02).
 *
 * @param key          clé stable : {@code file:<appel>/<nom>} ou {@code bg:<id>@<début>}
 * @param source       {@code FILE} ou {@code BACKGROUND}
 * @param state        {@code RUNNING}, {@code DONE}, {@code FAILED}, {@code KILLED} ou {@code LOST}
 * @param lastSignalAt dernier signe (ligne publiée, sortie)
 * @param tail         dernières lignes (sortie ou journal), au plus 8
 */
public record TrackedProcess(String key, String source, String name, String callId, String state,
        ProgressState progress, Integer exitCode, Instant startedAt, Instant lastSignalAt, Instant endedAt,
        List<String> tail) {

    /** En cours ? */
    public boolean running() {
        return "RUNNING".equals(state);
    }

    /** La forme envoyée (champs nuls omis, instants ISO-8601). */
    public Map<String, Object> toJson() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("key", key);
        out.put("source", source);
        put(out, "name", name != null ? name : progress == null ? null : progress.name());
        put(out, "callId", callId);
        out.put("state", state);
        if (progress != null) {
            put(out, "step", progress.step());
            put(out, "done", progress.done());
            put(out, "total", progress.total());
            put(out, "unit", progress.unit());
            put(out, "message", progress.msg());
        }
        put(out, "exitCode", exitCode != null ? exitCode : progress == null ? null : progress.exit());
        put(out, "startedAt", startedAt == null ? null : startedAt.toString());
        put(out, "lastSignalAt", lastSignalAt == null ? null : lastSignalAt.toString());
        put(out, "endedAt", endedAt == null ? null : endedAt.toString());
        if (tail != null && !tail.isEmpty()) {
            out.put("tail", tail);
        }
        return out;
    }

    private static void put(Map<String, Object> out, String field, Object value) {
        if (value != null) {
            out.put(field, value);
        }
    }
}
