package fr.claudegateway.runner.process;

import java.time.OffsetDateTime;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Le corps de {@code POST /runner/processes} (F-293 / SF-293-01) : l'instantané <b>complet</b> des process qu'un
 * runner suit. Le poste et le compte n'y figurent pas : ils viennent du jeton seul.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ProcessSnapshot(List<Entry> processes) {

    /** Un process de l'instantané. Tout est facultatif sauf {@code key} ; la gateway borne et normalise. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Entry(String key, String source, String name, String callId, String state, String step,
            Double done, Double total, String unit, String message, Integer exitCode, OffsetDateTime startedAt,
            OffsetDateTime lastSignalAt, OffsetDateTime endedAt, List<String> tail) {
    }
}
