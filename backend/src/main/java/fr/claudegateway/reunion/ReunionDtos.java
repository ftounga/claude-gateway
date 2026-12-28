package fr.claudegateway.reunion;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/** Les formes échangées par l'écran du mode réunion (F-306). */
public final class ReunionDtos {

    private ReunionDtos() {
    }

    /** Programmer la fiche du matin sur les sujets cochés ({@code runTime} absent ⇒ 07:30). */
    public record ScheduleRequest(List<UUID> workspaceIds, String runTime) {
    }

    /** Préparer maintenant la fiche des sujets donnés. */
    public record PrepareRequest(List<UUID> workspaceIds) {
    }

    /** La dernière fiche d'un sujet, sans son contenu. {@code ofToday} : produite aujourd'hui, heure de Paris. */
    public record BriefStamp(UUID id, OffsetDateTime producedAt, boolean ofToday, int chars) {
    }

    /** La dernière préparation d'une fiche : un statut de routine, ses instants, son coût en euros. */
    public record RunStamp(String status, OffsetDateTime startedAt, OffsetDateTime finishedAt, BigDecimal costEur) {
    }

    /**
     * Un sujet possible du mode réunion.
     *
     * @param routineId l'identifiant de sa routine « Fiche réunion », ou {@code null}
     * @param scheduled vrai si cette routine est active (programmée)
     * @param runTime   l'heure de la routine, ou {@code null}
     * @param lastBrief sa dernière fiche, ou {@code null}
     * @param lastRun   sa dernière préparation (en cours, faite, échouée, manquée), ou {@code null}
     */
    public record SubjectView(UUID workspaceId, String name, UUID hostId, UUID routineId, boolean scheduled,
            String runTime, BriefStamp lastBrief, RunStamp lastRun) {
    }

    /** Une fiche, telle que l'écran la lit. */
    public record BriefView(UUID id, UUID workspaceId, String subjectName, OffsetDateTime producedAt,
            boolean ofToday, String content) {
    }

    /** Le résultat de « Préparer maintenant » pour un sujet : parti, ou le refus et son motif. */
    public record PrepareResult(UUID workspaceId, String subjectName, boolean started, String code,
            String message) {
    }
}
