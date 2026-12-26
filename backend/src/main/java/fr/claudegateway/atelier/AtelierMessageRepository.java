package fr.claudegateway.atelier;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Persistance des messages Atelier (F-28 / SF-28-02). Lecture toujours filtrée sur {@code user_id}. */
@Repository
public interface AtelierMessageRepository extends JpaRepository<AtelierMessage, UUID> {

    /**
     * F-300 / SF-300-01 — (sujet, texte) des messages des sujets {@code workspaceIds} qui contiennent ce texte depuis
     * {@code since} : un ticket cité, vérifié ensuite mot pour mot (un {@code like} ne voit pas les frontières de
     * mot). Filtré {@code user_id} ; borné par {@code page}.
     */
    @Query("select m.workspaceId, m.content from AtelierMessage m where m.userId = :userId"
            + " and m.workspaceId in :workspaceIds and m.createdAt > :since and m.content like :pattern")
    List<Object[]> findCiting(@Param("userId") UUID userId, @Param("workspaceIds") Collection<UUID> workspaceIds,
            @Param("since") OffsetDateTime since, @Param("pattern") String pattern, Pageable page);

    List<AtelierMessage> findByWorkspaceIdAndUserIdOrderByCreatedAtAsc(UUID workspaceId, UUID userId);

    /**
     * F-235 / SF-235-08 (D16) — les 60 dernières demandes du compte d'une origine donnée (les paroles dites à
     * Jarvis, pour le banc du cerveau rapide). Toujours sous {@code user_id}.
     */
    List<AtelierMessage> findTop60ByUserIdAndViaAndRoleOrderByCreatedAtDesc(UUID userId, String via, String role);

    /**
     * F-240 / SF-240-01 — les dernières réponses du compte qui portent une ligne orale « 🎙 » (tours nés à la voix),
     * depuis un instant, pour la longueur écrite de la ligne dite. Toujours sous {@code user_id}, bornées à 500.
     */
    List<AtelierMessage> findTop500ByUserIdAndRoleAndCreatedAtGreaterThanEqualAndContentContainingOrderByCreatedAtDesc(
            UUID userId, String role, java.time.OffsetDateTime from, String fragment);

    /** F-239 / SF-239-09 — les messages Jarvis du compte depuis un instant (la journée), du plus ancien au plus récent. */
    List<AtelierMessage> findTop200ByUserIdAndViaAndCreatedAtGreaterThanEqualOrderByCreatedAtAsc(UUID userId, String via,
            java.time.OffsetDateTime from);

    /**
     * Les douze derniers messages du fil, du plus récent au plus ancien (F-202 / SF-202-01) : la matière
     * de Plume, bornée par le nombre ici et par un budget de caractères au service. Filtrée
     * {@code workspace_id} + {@code user_id}.
     */
    List<AtelierMessage> findTop12ByWorkspaceIdAndUserIdOrderByCreatedAtDesc(UUID workspaceId, UUID userId);

    /**
     * Les soixante messages d'un fil jusqu'à un instant, du plus récent au plus ancien (F-311 / SF-311-01) : la demande
     * qu'une réponse a close, et la réponse d'avant. Filtrée {@code workspace_id} + {@code user_id}.
     */
    List<AtelierMessage> findTop60ByWorkspaceIdAndUserIdAndCreatedAtLessThanEqualOrderByCreatedAtDesc(
            UUID workspaceId, UUID userId, java.time.OffsetDateTime until);

    /**
     * Les messages d'une origine et d'un rôle, créés après {@code after}, du plus ancien au plus récent
     * (F-232 / SF-232-03) : les fins de tour Jarvis que le compagnon Android annonce. Filtrée {@code user_id} ;
     * servie par l'index {@code (user_id, via, created_at)} (migration 194).
     */
    List<AtelierMessage> findTop20ByUserIdAndViaAndRoleAndCreatedAtGreaterThanOrderByCreatedAtAsc(UUID userId,
            String via, String role, java.time.OffsetDateTime after);

    /**
     * Les vingt derniers messages d'un rôle, du plus récent au plus ancien (F-225 / SF-225-03) : le point de situation
     * y cherche le dernier message <b>écrit par l'utilisateur</b> (les demandes automatiques des courses et des
     * routines sont écartées par le service). Filtrée {@code workspace_id} + {@code user_id}.
     */
    List<AtelierMessage> findTop20ByWorkspaceIdAndUserIdAndRoleOrderByCreatedAtDesc(UUID workspaceId, UUID userId,
            String role);

    /**
     * Rappel à la demande (F-162 / SF-162-01) : recherche <b>mot-clé</b> dans le contenu des messages
     * du fil, du plus récent au plus ancien, bornée par {@code pageable}.
     *
     * <p><b>Isolation stricte</b> : filtrée {@code workspace_id} <b>ET</b> {@code user_id} — un
     * utilisateur ne peut jamais rappeler les messages d'un autre, ni d'un autre workspace.</p>
     *
     * <p><b>Sur TOUT le fil</b> : aucune frontière de rejeu / compaction / « Nouveau départ » n'est
     * appliquée ici (contrairement à {@link #findByWorkspaceIdAndUserIdAndCreatedAtGreaterThanEqualOrderByCreatedAtAsc}).
     * {@code recall} retrouve donc même les tours résumés, repliés ou d'avant un « Nouveau départ ».</p>
     *
     * <p><b>Portabilité</b> : {@code LOWER(content) LIKE :term} (avec {@code :term} déjà encadré de
     * {@code %…%} et minuscule) — insensible à la casse et valide en H2 comme en PostgreSQL (pas de
     * {@code to_tsvector}, qui casserait les tests H2).</p>
     */
    @Query("select m from AtelierMessage m where m.workspaceId = :workspaceId and m.userId = :userId "
            + "and lower(m.content) like :term order by m.createdAt desc")
    List<AtelierMessage> searchByContent(@Param("workspaceId") UUID workspaceId,
            @Param("userId") UUID userId, @Param("term") String term, Pageable pageable);

    /**
     * Relecture <b>isolée</b> de messages par identifiants (F-162 / SF-162-06, recherche sémantique) :
     * charge les entités dont l'{@code id} est dans {@code ids}, <b>toujours filtrées {@code workspace_id}
     * ET {@code user_id}</b>. C'est la défense en profondeur du chemin sémantique : même si la recherche
     * vecteur (SQL natif) filtre déjà le tenant, cette relecture le refiltre — un id d'un autre
     * utilisateur / workspace ne peut jamais être matérialisé ici. L'ordre de la liste n'est pas garanti :
     * l'appelant réordonne selon l'ordre de similarité renvoyé par la recherche vecteur.
     */
    List<AtelierMessage> findByWorkspaceIdAndUserIdAndIdIn(UUID workspaceId, UUID userId,
            java.util.Collection<UUID> ids);

    /**
     * Rappel <b>à portée poste</b> (F-178 / SF-178-01) : même recherche mot-clé que
     * {@link #searchByContent}, mais sur un <b>ensemble</b> de fils — le terminal du poste et les sujets
     * de CE poste, tels que résolus par l'appelant depuis le terminal possédé. Toujours filtrée
     * {@code user_id} : un id de workspace d'autrui glissé dans l'ensemble ne remonte rien.
     */
    @Query("select m from AtelierMessage m where m.workspaceId in :workspaceIds and m.userId = :userId "
            + "and lower(m.content) like :term order by m.createdAt desc")
    List<AtelierMessage> searchByContentInWorkspaces(
            @Param("workspaceIds") java.util.Collection<UUID> workspaceIds,
            @Param("userId") UUID userId, @Param("term") String term, Pageable pageable);

    /**
     * Dernière activité de chaque fil d'un ensemble (F-178 / SF-178-02, {@code sujets_etat}) : lignes
     * {@code [workspaceId, max(createdAt)]}, toujours filtrées {@code user_id}.
     */
    @Query("select m.workspaceId, max(m.createdAt) from AtelierMessage m where m.workspaceId in :workspaceIds "
            + "and m.userId = :userId group by m.workspaceId")
    List<Object[]> lastActivityByWorkspace(@Param("workspaceIds") java.util.Collection<UUID> workspaceIds,
            @Param("userId") UUID userId);

    /**
     * F-236 / SF-236-26 — les tours du compte depuis {@code since} (carte d'activité 7 jours) : lignes
     * {@code [workspaceId, createdAt]} des messages de l'utilisateur, <b>filtrées {@code user_id}</b>, sans contenu.
     */
    @Query("select m.workspaceId, m.createdAt from AtelierMessage m where m.userId = :userId and m.role = 'USER' "
            + "and m.createdAt >= :since")
    List<Object[]> userTurnsSince(@Param("userId") UUID userId, @Param("since") java.time.OffsetDateTime since);

    /**
     * Relecture <b>isolée</b> du chemin sémantique à portée poste (F-178 / SF-178-01) : filtrée
     * {@code user_id} ET {@code workspace_id} dans l'ensemble des fils du poste (défense en profondeur).
     */
    List<AtelierMessage> findByUserIdAndWorkspaceIdInAndIdIn(UUID userId,
            java.util.Collection<UUID> workspaceIds, java.util.Collection<UUID> ids);

    /**
     * Numéro de tour d'un extrait (F-162 / SF-162-01) : nombre de messages d'un rôle donné (typiquement
     * {@code USER}) jusqu'à un instant inclus, dans le fil. Filtrée {@code workspace_id} + {@code user_id}
     * comme toutes les lectures de cette table. Sert à étiqueter chaque extrait « tour N ».
     */
    long countByWorkspaceIdAndUserIdAndRoleAndCreatedAtLessThanEqual(
            UUID workspaceId, UUID userId, String role, java.time.OffsetDateTime createdAt);

    /**
     * Offset de base du numéro de tour pour le résumé de compaction (F-162 / SF-162-02) : nombre de
     * messages d'un rôle donné (typiquement {@code USER}) <b>strictement antérieurs</b> à un instant,
     * dans le fil. Symétrique de {@link #countByWorkspaceIdAndUserIdAndRoleAndCreatedAtLessThanEqual}
     * (qui compte {@code <=}), utilisé ici pour numéroter les tours d'une fenêtre rejouée <b>à partir
     * du dernier tour résumé</b> — la compaction étant incrémentale, la frontière avance et le premier
     * tour de la fenêtre n'est pas le tour 1. « tour N » désigne ainsi le même tour que {@code recall}.
     * Filtrée {@code workspace_id} + {@code user_id} comme toutes les lectures de cette table.
     */
    long countByWorkspaceIdAndUserIdAndRoleAndCreatedAtLessThan(
            UUID workspaceId, UUID userId, String role, java.time.OffsetDateTime createdAt);

    /**
     * Messages postérieurs à la frontière de rejeu du fil (F-39 / SF-39-04) : ce que l'agent a
     * encore en mémoire après un « nouveau départ ». Filtrée sur {@code user_id} comme toutes les
     * lectures de cette table.
     */
    List<AtelierMessage> findByWorkspaceIdAndUserIdAndCreatedAtGreaterThanEqualOrderByCreatedAtAsc(
            UUID workspaceId, UUID userId, java.time.OffsetDateTime since);

    /**
     * Les réponses de l'agent de plusieurs sujets depuis un instant (F-231 / SF-231-06, compteur « À envoyer » du
     * tableau du client) : une seule lecture pour tous les sujets d'un poste, sous {@code user_id}.
     */
    List<AtelierMessage> findByUserIdAndWorkspaceIdInAndRoleAndCreatedAtGreaterThanEqualOrderByCreatedAtAsc(
            UUID userId, java.util.Collection<UUID> workspaceIds, String role, java.time.OffsetDateTime since);

    /**
     * Combien de messages sont antérieurs au marqueur de repli du nouveau départ manuel
     * (F-117 / SF-117-05) : le nombre de messages que l'écran replie derrière « Voir l'historique ».
     * Tous rôles confondus — l'affichage replie le fil entier, comme {@code turns} le compte. Filtrée
     * sur {@code user_id} comme toutes les lectures de cette table.
     */
    long countByWorkspaceIdAndUserIdAndCreatedAtLessThan(UUID workspaceId, UUID userId,
            java.time.OffsetDateTime foldedAt);

    /**
     * Le dernier message d'un rôle dans le fil (F-211 / SF-211-01) : le dernier message utilisateur
     * borne « depuis ton dernier tour ». Filtrée {@code workspace_id} + {@code user_id}.
     */
    java.util.Optional<AtelierMessage> findFirstByWorkspaceIdAndUserIdAndRoleOrderByCreatedAtDesc(
            UUID workspaceId, UUID userId, String role);

    /**
     * Les derniers messages du terminal jusqu'à un instant inclus (F-313 / SF-313-01) : le relecteur ne voit jamais une
     * preuve postérieure au message. Filtrée {@code workspace_id} + {@code user_id}.
     */
    List<AtelierMessage> findTop200ByWorkspaceIdAndUserIdAndCreatedAtLessThanEqualOrderByCreatedAtDesc(
            UUID workspaceId, UUID userId, java.time.OffsetDateTime until);

    /** Purge à la suppression du compte (SF-11-03). */
    void deleteByUserId(UUID userId);

    /** Purge des messages d'un workspace supprimé (SF-11-03) : sans elle, ils restent orphelins. */
    void deleteByWorkspaceId(UUID workspaceId);

    /**
     * Combien de <b>tours</b> ont été demandés sur ces projets depuis une date (F-140 / SF-140-01).
     *
     * <p>Un tour = un message de l'utilisateur. C'est l'autre moitié de la mesure : le dénominateur
     * de « combien d'appels d'outils faut-il pour répondre ». Les projets sont ceux du poste, et le
     * filtre porte aussi sur {@code user_id}.</p>
     */
    long countByUserIdAndWorkspaceIdInAndRoleAndCreatedAtGreaterThanEqual(UUID userId,
            java.util.Collection<UUID> workspaceIds, String role, java.time.OffsetDateTime since);

    /**
     * F-237 / SF-237-01 — les messages <b>de chantier</b> d'un sujet (rattachement des pièces, besoin initial),
     * bornés ; isolation {@code user_id}.
     */
    List<AtelierMessage> findTop2000ByWorkspaceIdAndUserIdAndChantierNumberIsNotNullOrderByCreatedAtAsc(
            UUID workspaceId, UUID userId);

    /** F-245 / SF-245-04 — les 200 derniers messages d'un fil depuis un instant (le fil du jour) ; isolation {@code user_id}. */
    List<AtelierMessage> findTop200ByWorkspaceIdAndUserIdAndCreatedAtGreaterThanEqualOrderByCreatedAtDesc(
            UUID workspaceId, UUID userId, java.time.OffsetDateTime since);

    /** F-245 / SF-245-03 — un message du compte (la ligne-lien à terminer) ; isolation {@code user_id}. */
    java.util.Optional<AtelierMessage> findByIdAndUserId(UUID id, UUID userId);


    /**
     * Rattache au chantier {@code chantier} les messages {@code ids} encore sans chantier (F-295 / SF-295-03) — le
     * message et les précisions d'un tour du fil du sujet qui a fait avancer ce chantier. Toujours sous {@code user_id}
     * + {@code workspace_id} ; un message déjà rattaché n'est jamais déplacé.
     */
    @Modifying
    @Transactional
    @Query("update AtelierMessage m set m.chantierNumber = :chantier where m.userId = :userId "
            + "and m.workspaceId = :workspaceId and m.id in :ids and m.chantierNumber is null")
    int attachToChantier(@Param("userId") UUID userId, @Param("workspaceId") UUID workspaceId,
            @Param("ids") List<UUID> ids, @Param("chantier") Integer chantier);

    /**
     * Les paroles de l'utilisateur qui contiennent un texte, dans plusieurs terminaux, les plus récentes d'abord
     * (F-312 / SF-312-01 : captures Teams du poste) : {@code [workspace_id, created_at, content]}. Filtré
     * {@code user_id}.
     */
    @Query("select m.workspaceId, m.createdAt, m.content from AtelierMessage m where m.userId = :userId "
            + "and m.workspaceId in :workspaceIds and m.role = 'USER' and m.createdAt >= :since "
            + "and m.content like concat('%', :text, '%') order by m.createdAt desc")
    List<Object[]> findUserTextsContaining(@Param("userId") UUID userId,
            @Param("workspaceIds") java.util.Collection<UUID> workspaceIds,
            @Param("since") java.time.OffsetDateTime since, @Param("text") String text,
            org.springframework.data.domain.Limit limit);
}
