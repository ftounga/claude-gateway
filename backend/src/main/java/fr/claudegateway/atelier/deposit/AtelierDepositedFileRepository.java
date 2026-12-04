package fr.claudegateway.atelier.deposit;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Accès aux fichiers déposés (F-115). Toute lecture est filtrée par le couple d'isolation
 * {@code (user_id, workspace_id)} : jamais un {@code findById} nu.
 */
public interface AtelierDepositedFileRepository extends JpaRepository<AtelierDepositedFile, UUID> {

    /** Une pièce du terminal, sous le compte (F-228 / SF-228-01) — jamais un chemin libre. */
    java.util.Optional<AtelierDepositedFile> findByIdAndUserIdAndWorkspaceId(UUID id, UUID userId, UUID workspaceId);

    /**
     * Dépôts <b>non consommés</b> d'un projet possédé, du plus ancien au plus récent — c'est ce que la
     * consigne du prochain tour lira (SF-115-03).
     */
    List<AtelierDepositedFile> findByUserIdAndWorkspaceIdAndConsumedAtIsNullOrderByCreatedAtAsc(
            UUID userId, UUID workspaceId);

    /**
     * Dépôts <b>explicitement désignés</b> et encore libres d'un projet possédé (F-169 / SF-169-02) :
     * exactement les {@code ids} donnés, filtrés par le couple d'isolation {@code (user_id,
     * workspace_id)} <b>et</b> non consommés — c'est ce qu'un envoi avec pièces jointes attache à son
     * message. Un id d'autrui, d'un autre workspace, inconnu ou déjà consommé n'est jamais remonté.
     */
    List<AtelierDepositedFile> findByUserIdAndWorkspaceIdAndIdInAndConsumedAtIsNullOrderByCreatedAtAsc(
            UUID userId, UUID workspaceId, Collection<UUID> ids);

    /**
     * Dépôts <b>désignés par leur chemin</b> et encore libres d'un projet possédé (F-282 / SF-282-01) : ce qu'une
     * précision envoyée pendant un tour porte par ses marqueurs {@code [Image #N = chemin]}. Filtre d'isolation
     * {@code (user_id, workspace_id)} et non consommés — le dépôt d'un autre au même chemin n'est jamais remonté.
     */
    List<AtelierDepositedFile> findByUserIdAndWorkspaceIdAndPathInAndConsumedAtIsNullOrderByCreatedAtAsc(
            UUID userId, UUID workspaceId, Collection<String> paths);

    /**
     * Dépôts joints aux messages donnés d'un projet possédé (F-169 / SF-169-02) : c'est ce que le
     * rechargement du fil ({@code GET /chat}) rend, par message, pour les puces de la bulle. Filtre
     * d'isolation {@code (user_id, workspace_id)} — jamais les pièces jointes d'un autre.
     */
    List<AtelierDepositedFile> findByUserIdAndWorkspaceIdAndMessageIdInOrderByCreatedAtAsc(
            UUID userId, UUID workspaceId, Collection<UUID> messageIds);

    /**
     * Chemins de <b>tous</b> les dépôts d'un projet possédé, consommés ou non (F-201 / SF-201-01) :
     * ce sont les noms déjà pris, qu'un nouveau dépôt ne doit jamais écraser. Filtre d'isolation
     * {@code (user_id, workspace_id)}.
     */
    @Query("select d.path from AtelierDepositedFile d where d.userId = :userId and d.workspaceId = :workspaceId")
    List<String> findPathsByUserIdAndWorkspaceId(@Param("userId") UUID userId,
            @Param("workspaceId") UUID workspaceId);

    /**
     * <b>Tous</b> les dépôts d'un projet possédé, consommés ou non (F-205 / SF-205-01) : les seuls
     * fichiers qu'un besoin peut joindre. Filtre d'isolation {@code (user_id, workspace_id)}.
     */
    List<AtelierDepositedFile> findByUserIdAndWorkspaceIdOrderByCreatedAtAsc(UUID userId, UUID workspaceId);

    /** Purge des dépôts d'un projet (suppression de projet / de compte). */
    void deleteByWorkspaceId(UUID workspaceId);

    /** Purge des dépôts d'un utilisateur (suppression de compte). */
    void deleteByUserId(UUID userId);
}
