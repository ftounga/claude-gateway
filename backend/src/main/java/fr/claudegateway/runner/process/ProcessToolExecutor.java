package fr.claudegateway.runner.process;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;

import fr.claudegateway.atelier.Workspace;

/**
 * Exécute {@code process_status} (F-293 / SF-293-03). Le périmètre est celui du terminal <b>possédé</b> : le compte du
 * tour et le poste du terminal, jamais un identifiant venu du modèle. Ne lève jamais vers la boucle.
 */
@Component
public class ProcessToolExecutor {

    /** Le résultat rendu au modèle. */
    public record Outcome(String content, boolean error) {
    }

    private final BackgroundProcessService service;
    private final Clock clock;

    public ProcessToolExecutor(BackgroundProcessService service, Clock clock) {
        this.service = service;
        this.clock = clock;
    }

    public Outcome execute(UUID userId, Workspace workspace, JsonNode input) {
        if (userId == null || workspace == null || !userId.equals(workspace.getUserId())
                || workspace.getHostId() == null) {
            return new Outcome("Aucun poste derrière ce terminal : pas de travaux de fond à lire.", true);
        }
        try {
            String filter = input == null || !input.hasNonNull("nom") ? null
                    : input.get("nom").asText("").strip().toLowerCase(Locale.ROOT);
            List<BackgroundProcessView> processes = service.list(userId, workspace.getHostId(), null).stream()
                    .filter(p -> filter == null || filter.isEmpty()
                            || p.name().toLowerCase(Locale.ROOT).contains(filter))
                    .toList();
            return new Outcome(ProcessDigest.describe(processes, OffsetDateTime.now(clock), workspace.getId()),
                    false);
        } catch (RuntimeException e) {
            return new Outcome("Lecture des travaux de fond momentanément indisponible : regarde les journaux du "
                    + "poste.", true);
        }
    }

    /**
     * F-308 / SF-308-02 : la note du relevé de tour pour les tâches de fond <b>du sujet</b> encore en cours
     * ({@code ""} si aucune). Périmètre du terminal possédé (compte + poste), filtré par sujet. Ne lève jamais
     * vers la boucle : une panne rend {@code ""}.
     */
    public String runningTurnNote(UUID userId, Workspace workspace) {
        if (userId == null || workspace == null || !userId.equals(workspace.getUserId())
                || workspace.getHostId() == null) {
            return "";
        }
        try {
            List<BackgroundProcessView> processes = service.list(userId, workspace.getHostId(), workspace.getId());
            return ProcessDigest.turnNote(processes, OffsetDateTime.now(clock));
        } catch (RuntimeException e) {
            return "";
        }
    }
}
