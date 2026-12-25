package fr.claudegateway.atelier;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

/**
 * Persistance des workspaces Atelier (F-28). Toute lecture propre à un utilisateur passe par une
 * méthode filtrant sur {@code user_id} (isolation multi-tenant). Aucune logique métier ici.
 *
 * <p><b>F-292 / SF-292-02</b> : les lectures de <b>liste</b> excluent les sujets archivés (corbeille, fusion) ;
 * les lectures <b>par identifiant</b> les voient toujours.</p>
 */
@Repository
public interface WorkspaceRepository extends JpaRepository<Workspace, UUID> {

    /** Lecture isolée : un workspace n'est visible que par son propriétaire. */
    Optional<Workspace> findByIdAndUserId(UUID id, UUID userId);

    /** Workspaces d'un utilisateur, les plus récents d'abord (isolation {@code user_id}). */
    @Query("select w from Workspace w where w.userId = :userId and w.archivedAt is null order by w.createdAt desc")
    List<Workspace> findByUserIdOrderByCreatedAtDesc(@Param("userId") UUID userId);

    /**
     * <b>Tous</b> les workspaces d'un utilisateur, archivés compris (F-292 / SF-292-02) : la purge du compte et le
     * nommage de la consommation doivent voir aussi la corbeille et les sujets fusionnés.
     */
    @Query("select w from Workspace w where w.userId = :userId order by w.createdAt desc")
    List<Workspace> findAllIncludingArchived(@Param("userId") UUID userId);

    /** La corbeille d'un poste (F-292 / SF-292-02) : sujets archivés sans cible de fusion, plus récents d'abord. */
    @Query("select w from Workspace w where w.userId = :userId and w.hostId = :hostId and w.archivedAt is not null "
            + "and w.mergedIntoId is null order by w.archivedAt desc")
    List<Workspace> findTrashOfHost(@Param("userId") UUID userId, @Param("hostId") UUID hostId);

    /**
     * Les sujets à la corbeille depuis avant {@code threshold} (F-292 / SF-292-02) : requête <b>système</b> de la
     * purge — tous tenants confondus, chaque ligne restant rattachée à son propriétaire.
     */
    @Query("select w from Workspace w where w.archivedAt is not null and w.mergedIntoId is null "
            + "and w.archivedAt < :threshold")
    List<Workspace> findTrashedBefore(@Param("threshold") java.time.OffsetDateTime threshold);

    /** Les sujets fusionnés dans {@code targetId} (F-292 / SF-292-03), isolation {@code user_id}. */
    List<Workspace> findByUserIdAndMergedIntoIdOrderByArchivedAtAsc(UUID userId, UUID targetId);

    /** Les sujets fusionnés d'un poste (F-292 / SF-292-03) : historiques repris, lisibles par le rappel du poste. */
    @Query("select w from Workspace w where w.userId = :userId and w.hostId = :hostId and w.mergedIntoId is not null "
            + "order by w.archivedAt asc")
    List<Workspace> findMergedOfHost(@Param("userId") UUID userId, @Param("hostId") UUID hostId);

    /**
     * <b>Projets</b> rattachés à un poste (F-48 / SF-48-01), isolation {@code user_id}.
     *
     * <p>Le <b>terminal du poste</b> (F-74 / SF-74-01) en est exclu : ce n'est pas un projet. Sans
     * cette exclusion, la carte du poste montrerait un projet fantôme, le contrôle de doublon de
     * {@code openOnHost} interdirait d'ouvrir un vrai projet sur la racine, et un poste portant son
     * terminal ne serait plus jamais supprimable (F-69).</p>
     */
    @Query("select w from Workspace w where w.userId = :userId and w.hostId = :hostId and w.hostTerminal = false "
            + "and w.teamsTerminal = false and w.archivedAt is null")
    List<Workspace> findByUserIdAndHostIdAndHostTerminalFalseAndTeamsTerminalFalse(
            @Param("userId") UUID userId, @Param("hostId") UUID hostId);

    /**
     * Le <b>terminal du poste</b> (F-74 / SF-74-01), isolation {@code user_id}. Il n'y en a qu'un
     * par poste : l'endpoint qui l'expose le <b>retrouve ou le crée</b>, jamais deux fois.
     */
    Optional<Workspace> findFirstByUserIdAndHostIdAndHostTerminalTrue(UUID userId, UUID hostId);

    /**
     * Le <b>terminal Teams</b> d'un poste (F-89 / SF-89-01), isolation {@code user_id}. Un seul par
     * poste, pour la même raison qu'en F-74 : un second couperait la conversation en deux.
     */
    Optional<Workspace> findFirstByUserIdAndHostIdAndTeamsTerminalTrue(UUID userId, UUID hostId);

    /**
     * Projets <b>sans poste</b> (F-71 / SF-71-01), isolation {@code user_id} : un dépôt GitHub, une
     * archive importée, ou un projet pas encore rattaché à une machine. Ils existent depuis F-48
     * ({@code host_id} nullable) mais n'apparaissaient sur aucune carte de l'accueil.
     */
    @Query("select w from Workspace w where w.userId = :userId and w.hostId is null and w.archivedAt is null")
    List<Workspace> findByUserIdAndHostIdIsNull(@Param("userId") UUID userId);

    /**
     * <b>Tous</b> les terminaux d'un poste (F-191 / SF-191-01), isolation {@code user_id} : les sujets,
     * la racine et le terminal Teams — la bande des tâches montre tout ce qui tourne sur le poste.
     */
    @Query("select w from Workspace w where w.userId = :userId and w.hostId = :hostId and w.archivedAt is null")
    List<Workspace> findByUserIdAndHostId(@Param("userId") UUID userId, @Param("hostId") UUID hostId);

    /**
     * Le <b>fil Jarvis</b> du compte (F-245 / SF-245-01), isolation {@code user_id} : au plus un, par la contrainte
     * {@code UNIQUE} de {@code jarvis_thread_user_id}.
     */
    Optional<Workspace> findFirstByUserIdAndJarvisThreadUserId(UUID userId, UUID jarvisThreadUserId);

    /**
     * Le <b>sujet dédié au relevé</b> d'un poste (F-247 / SF-247-18), isolation {@code user_id} : au plus un, par la
     * contrainte {@code UNIQUE} de {@code jarvis_releve_host_id}.
     */
    Optional<Workspace> findFirstByUserIdAndJarvisReleveHostId(UUID userId, UUID jarvisReleveHostId);

    /** Purge à la suppression du compte (SF-11-03), après effacement des fichiers du stockage. */
    void deleteByUserId(UUID userId);

    /**
     * Sessions Managed Agents <b>ouvertes et âgées</b> (F-117 / SF-117-04) : celles portant un
     * {@code agent_session_id} dont l'ouverture ({@code agent_session_started_at}, jusqu'ici stocké
     * mais jamais lu) est antérieure au seuil. Requête <b>système</b> du reaper — tous tenants
     * confondus, chaque session restant rattachée à son workspace, donc à son propriétaire.
     */
    List<Workspace> findByAgentSessionIdIsNotNullAndAgentSessionStartedAtBefore(
            java.time.OffsetDateTime threshold);

    /**
     * Tous les terminaux d'un poste, archivés et fusionnés compris : {@code [id, name]} (F-312 / SF-312-01). Isolation
     * {@code user_id}.
     */
    @Query("select w.id, w.name from Workspace w where w.userId = :userId and w.hostId = :hostId")
    List<Object[]> findTerminalNamesOfHost(@Param("userId") UUID userId, @Param("hostId") UUID hostId);
}
