package fr.claudegateway.runner.process;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Un process de fond tel que l'écran le lit (F-293 / SF-293-01). Durées, pourcentage, débit et fin estimée sont
 * calculés <b>à l'affichage</b> (une durée calculée au serveur vieillit dans le navigateur).
 */
public record BackgroundProcessView(UUID id, UUID hostId, String hostName, UUID workspaceId, String workspaceName,
        String name, String source, String state, String step, Double done, Double total, String unit,
        String message, Integer exitCode, List<String> tail, OffsetDateTime startedAt, OffsetDateTime lastSignalAt,
        OffsetDateTime endedAt) {

    static BackgroundProcessView of(BackgroundProcess p, String hostName, String workspaceName) {
        return new BackgroundProcessView(p.getId(), p.getHostId(), hostName, p.getWorkspaceId(), workspaceName,
                p.getName(), p.getSource().name(), p.getState().name(), p.getStep(), p.getDone(), p.getTotal(),
                p.getUnit(), p.getMessage(), p.getExitCode(),
                p.getTail() == null ? List.of() : List.of(p.getTail().split("\n")),
                p.getStartedAt(), p.getLastSignalAt(), p.getEndedAt());
    }
}
