package fr.claudegateway.atelier;

import java.time.OffsetDateTime;
import java.util.UUID;

import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.annotations.UuidGenerator;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Espace de travail Atelier (F-28 / Claude Code Lite). Un projet importé par un utilisateur : les
 * fichiers vivent dans le {@link fr.claudegateway.atelier.storage.WorkspaceStorage} (objet), jamais
 * en base. {@link #userId} est la racine de l'isolation multi-tenant : tout accès filtre {@code user_id}.
 */
@Entity
@Table(name = "workspaces")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Workspace {

    @Id
    @GeneratedValue
    @UuidGenerator
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    /** Propriétaire (= {@code users.id}). Filtre d'isolation obligatoire. */
    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "name", nullable = false, length = 255)
    private String name;

    /**
     * Provenance des fichiers (F-31 / SF-31-02) : {@code ARCHIVE} (zip téléversé, historique) ou
     * {@code GIT} (dépôt monté par le fournisseur). {@code ARCHIVE} par défaut, y compris pour les
     * lignes créées avant la migration 043.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "source", nullable = false, length = 16)
    @Builder.Default
    private WorkspaceSource source = WorkspaceSource.ARCHIVE;

    /** URL publique du dépôt monté ({@code https://github.com/owner/repo}), source {@code GIT} seule. */
    @Column(name = "git_repo_url", length = 500)
    private String gitRepoUrl;

    /** Propriétaire du dépôt (organisation ou utilisateur GitHub). */
    @Column(name = "git_owner", length = 100)
    private String gitOwner;

    /** Nom du dépôt. */
    @Column(name = "git_repo", length = 100)
    private String gitRepo;

    /**
     * Branche montée dans la sandbox. C'est aussi la <b>branche de base</b> d'un push : y pousser est
     * refusé (ADR-015). Aucun secret : le jeton d'accès vit chiffré dans {@code user_git_credentials}.
     */
    @Column(name = "git_branch", length = 255)
    private String gitBranch;

    /**
     * Cible d'exécution des outils (F-38 / SF-38-05, décision D1) : {@code SANDBOX} (historique) ou
     * {@code RUNNER} (machine de l'utilisateur, via le canal WebSocket runner). {@code SANDBOX} par
     * défaut, y compris pour les lignes créées avant la migration 048.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "execution_target", nullable = false, length = 16)
    @Builder.Default
    private WorkspaceExecutionTarget executionTarget = WorkspaceExecutionTarget.SANDBOX;

    /**
     * <b>Poste</b> sur lequel ce projet vit (= {@code runner_hosts.id}), F-48 / SF-48-01.
     *
     * <p>C'est le déplacement d'unité de F-48 : la racine, le runner et l'appairage appartiennent
     * désormais à la machine, et le projet n'est qu'un dossier dessous. Les colonnes
     * {@code runner_root_name}, {@code runner_elevated} et {@code runner_shell} (migrations 052, 053
     * et 063) ont déménagé sur {@code runner_hosts} pour cette raison : elles décrivaient une
     * machine, pas un projet.</p>
     *
     * <p>{@code null} tant que le projet n'est rattaché à aucun poste — un projet en cible
     * {@code SANDBOX} n'en a aucun besoin.</p>
     */
    @Column(name = "host_id")
    private UUID hostId;

    /**
     * Chemin du projet <b>relatif à la racine du poste</b> (F-48 / SF-48-01), séparateur {@code /}.
     * La chaîne vide désigne la racine elle-même — un poste peut n'héberger qu'un projet.
     *
     * <p>C'est cette valeur qui voyage dans chaque {@code tool_call} et qui donne au runner le
     * <b>dossier de départ</b> du tour. Depuis F-73 / SF-73-01, elle ne le borne plus : le
     * confinement a été retiré parce qu'il n'existait déjà pas pour {@code bash}.</p>
     */
    @Column(name = "project_path", length = 512)
    private String projectPath;

    /**
     * Vrai si cette ligne est le <b>terminal du poste</b> (F-74 / SF-74-01) et non un projet : un
     * terminal rattaché à la machine, posé à sa racine, pour les gestes qui n'appartiennent à aucun
     * projet — cloner un dépôt le premier jour, monter un VPN, lancer {@code terraform}.
     *
     * <p><b>Pourquoi une ligne de {@code workspaces} et pas une table à part</b> (décision D1 du
     * cadrage F-74) : tout ce qui fait un terminal pend déjà à {@code workspace_id} — la
     * conversation, le fil et sa frontière de rejeu, la session d'agent, la porte de confirmation,
     * le journal du runner, le registre des terminaux vivants (F-70), le relevé d'usage par tour
     * (F-61), l'héritage de gouvernance (F-75). Réutiliser la ligne donne « un terminal comme les
     * autres » <b>littéralement</b>, au lieu de le réécrire.</p>
     *
     * <p><b>Ce n'est pas un projet</b>, et trois lectures en dépendent (décision D3) :
     * {@link WorkspaceService#listByHost} l'exclut, sans quoi la carte du poste gagnerait un projet
     * fantôme, le contrôle de doublon de {@link WorkspaceService#openOnHost} interdirait d'ouvrir un
     * vrai projet sur la racine, et la garde de suppression de F-69 — « refusé tant qu'il reste des
     * projets » — deviendrait impossible à satisfaire. Symétriquement, supprimer le poste supprime
     * son terminal : il ne désigne plus rien sans sa machine.</p>
     *
     * <p>{@code false} par défaut ici <b>et en base</b> (migration 074) : toute ligne écrite avant
     * cette colonne, et tout {@code INSERT} qui l'omettrait, reste un projet.</p>
     */
    @Column(name = "host_terminal", nullable = false)
    @Builder.Default
    private boolean hostTerminal = false;

    /**
     * Vrai si cette ligne est le <b>terminal Teams</b> du poste (F-89 / SF-89-01) : le terminal où
     * l'on parle de réunions et de conversations, et <b>le seul</b> où l'agent reçoit les outils
     * {@code teams_*} et où le fil sait afficher autre chose que du texte (SF-89-02).
     *
     * <p><b>Un second booléen, et non une énumération</b> (décision D-89-2) : un {@code kind}
     * obligerait à relire toutes les requêtes existantes pour y ajouter {@code kind = 'PROJECT'} ;
     * un booléen à {@code false} par défaut laisse chaque ligne et chaque lecture existantes justes
     * par construction. Même arbitrage qu'en F-74, pour la même raison.</p>
     *
     * <p><b>Et non {@link #hostTerminal} réutilisé</b> : le terminal du poste ouvre un shell à la
     * racine de la machine ; celui-ci ne parle jamais à un shell. Les confondre ferait apparaître
     * des cartes de réunion dans le terminal du poste — ce que la règle non négociable du cadrage
     * interdit : <i>un terminal de projet reste textuel pour toujours</i>.</p>
     *
     * <p>Comme le terminal du poste, <b>ce n'est pas un projet</b> : {@link WorkspaceService#listByHost}
     * l'exclut, et supprimer le poste le supprime.</p>
     *
     * <p>{@code false} par défaut ici <b>et en base</b> (migration 078).</p>
     */
    @Column(name = "teams_terminal", nullable = false)
    @Builder.Default
    private boolean teamsTerminal = false;

    /**
     * Le <b>fil Jarvis</b> du compte (F-245 / SF-245-01, D1) : égal à {@link #userId} sur l'unique espace de ce type
     * du compte, {@code null} partout ailleurs (toute ligne existante). La contrainte {@code UNIQUE} de la migration
     * 245 porte « un fil par utilisateur », y compris sous deux créations concurrentes.
     *
     * <p>Patron de {@link #hostTerminal} et {@link #teamsTerminal} : une ligne de {@code workspaces} hérite du rejeu,
     * de la compaction, du cache et de l'écran du terminal. <b>Ce n'est pas un sujet</b> : l'univers de Jarvis, les
     * projets sans poste (« Hébergé ») et les routines l'excluent ; il n'est ni supprimable ni renommable par
     * l'utilisateur (la purge du compte, elle, le supprime comme le reste).</p>
     */
    @Column(name = "jarvis_thread_user_id", updatable = false)
    private UUID jarvisThreadUserId;

    /** Vrai si cette ligne est le fil Jarvis du compte (F-245 / SF-245-01). */
    public boolean isJarvisThread() {
        return jarvisThreadUserId != null;
    }

    /**
     * Le <b>sujet dédié au relevé</b> d'un poste (F-247 / SF-247-18) : égal à {@link #hostId} sur l'unique sujet
     * « Jarvis — relevé » du poste, {@code null} partout ailleurs. C'est là, et jamais dans un sujet de travail du PO,
     * que tourne la mise en place du relevé (incident du 2026-11-05). Contrainte {@code UNIQUE} : un par poste.
     *
     * <p>Rangé discrètement : absent de la liste des sujets, des projets du poste ({@code listByHost}), de l'univers et
     * de l'activité de Jarvis ; supprimé avec le poste.</p>
     */
    @Column(name = "jarvis_releve_host_id")
    private UUID jarvisReleveHostId;

    /** Vrai si cette ligne est le sujet dédié au relevé de son poste (F-247 / SF-247-18). */
    public boolean isJarvisReleve() {
        return jarvisReleveHostId != null;
    }

    /**
     * Vrai si le projet est adossé à un dépôt Git (F-31 / SF-31-02). Volontairement null-tolérant :
     * une entité construite hors du builder (tests, désérialisation partielle) n'est pas un projet
     * Git, et le chemin le plus sûr — celui de l'archive — reste le comportement par défaut.
     */
    public boolean isGit() {
        return source == WorkspaceSource.GIT;
    }

    /** Source du projet, {@code ARCHIVE} par défaut si elle n'a pas été renseignée. */
    public WorkspaceSource sourceOrDefault() {
        return source == null ? WorkspaceSource.ARCHIVE : source;
    }

    /**
     * Cible d'exécution, {@code SANDBOX} par défaut si elle n'a pas été renseignée. Même discipline
     * null-tolérante que {@link #sourceOrDefault()} : une entité construite hors du builder retombe
     * sur le chemin historique, jamais sur le mode le plus puissant.
     */
    public WorkspaceExecutionTarget executionTargetOrDefault() {
        return executionTarget == null ? WorkspaceExecutionTarget.SANDBOX : executionTarget;
    }

    /** Vrai si les outils de ce projet s'exécutent sur la machine de l'utilisateur (F-38 / SF-38-05). */
    /** Vrai si le projet vit sur la machine de l'utilisateur (F-38 / SF-38-15). */
    public boolean isLocal() {
        return source == WorkspaceSource.LOCAL;
    }

    public boolean isRunnerTarget() {
        return executionTargetOrDefault() == WorkspaceExecutionTarget.RUNNER;
    }

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    /**
     * Frontière de rejeu du fil d'Atelier (F-39 / SF-39-04, décision D5) : les messages antérieurs
     * ne repartent plus chez le fournisseur. {@code null} — le cas de tous les projets existants —
     * signifie que tout l'historique est rejoué, exactement comme avant.
     *
     * <p>Un « nouveau départ » <b>ne supprime rien</b> : la conversation reste lisible à l'écran,
     * seule change la mémoire que l'agent en a. C'est ce qui rend le geste réversible.</p>
     */
    @Column(name = "chat_thread_started_at")
    private OffsetDateTime chatThreadStartedAt;

    /**
     * Résumé de compaction du fil d'Atelier (F-117 / SF-117-01) : quand le texte rejoué dépasse le
     * seuil de sécurité sous la fenêtre du modèle, les tours antérieurs à {@link #chatThreadStartedAt}
     * sont résumés en un bloc compact, et ce résumé est <b>injecté en tête</b> de ce qui repart au
     * fournisseur — l'affichage, lui, garde tout (aucun message supprimé).
     *
     * <p>{@code null} — le cas de tous les projets existants — signifie qu'aucune compaction n'a eu
     * lieu et que le fil est rejoué exactement comme avant F-117. Un « nouveau départ » (SF-39-04)
     * l'efface : repartir propre, c'est aussi oublier le résumé.</p>
     */
    @Column(name = "chat_thread_summary", columnDefinition = "text")
    private String chatThreadSummary;

    /**
     * Marqueur de repli d'affichage du nouveau départ manuel (F-117 / SF-117-05).
     *
     * <p>Un « nouveau départ » (F-39 / SF-39-04) et la compaction automatique (SF-117-01) posent la
     * <b>même</b> frontière {@link #chatThreadStartedAt} : elle ne peut donc pas, à elle seule,
     * distinguer le geste humain — dont l'ancien fil doit se replier derrière « Voir l'historique »
     * — de la compaction silencieuse, qui garde tout affiché. Cette colonne est posée
     * <b>uniquement</b> par le restart manuel ({@code AtelierThreadService.restart}), <b>jamais</b>
     * par la compaction : elle marque le point avant lequel l'affichage se replie.</p>
     *
     * <p><b>Point fixe</b> : une compaction survenant après un nouveau départ déplace
     * {@link #chatThreadStartedAt} mais laisse ce marqueur inchangé — le repli ne s'étend donc pas
     * silencieusement. {@code null} — le cas de tous les projets existants — signifie qu'aucun
     * nouveau départ n'a eu lieu : aucun repli, comportement d'avant SF-117-05.</p>
     */
    @Column(name = "chat_history_folded_at")
    private OffsetDateTime chatHistoryFoldedAt;

    /**
     * Mode du dernier tour du fil (F-121 / SF-121-10), à l'image du <i>plan mode</i> de Claude Code :
     * {@code ANSWER_PLAN} (répondre / proposer un plan sans muter) ou {@code ACT} (panoplie complète).
     *
     * <p>{@code null} — le cas de tous les projets existants — vaut {@code ACT} (comportement d'avant
     * SF-121-10 : le mode était choisi par tour, jamais persisté). Persisté en fin de tour au mode du
     * tour, il <b>restaure le sélecteur de mode</b> à l'ouverture du projet. Un « nouveau départ »
     * (SF-39-04) le remet à {@code null}.</p>
     */
    @Column(name = "chat_thread_mode", length = 16)
    private String chatThreadMode;

    /**
     * Dernier plan de travail encore actif du fil (F-121 / SF-121-10), au format JSON : la liste des
     * étapes ({@code title}/{@code status}) posées par {@code set_plan} ou {@code exit_plan_mode}.
     *
     * <p>{@code null} — le cas de tous les projets existants — signifie qu'aucun plan n'est reporté (le
     * plan était jeté à chaque tour avant SF-121-10). Persisté en fin de tour (dernier plan <b>non
     * vide et non entièrement terminé</b>), il est <b>réinjecté dans la consigne</b> du tour suivant
     * (jamais la consigne système : cache F-134 préservé) et <b>rendu à l'écran</b>. Un « nouveau
     * départ » (SF-39-04) l'efface.</p>
     */
    @Column(name = "chat_thread_plan", columnDefinition = "text")
    private String chatThreadPlan;

    /**
     * Session sandbox en cours pour ce workspace (F-30 SF-30-04, ADR-014), ou {@code null} si aucune.
     * La sandbox et son système de fichiers survivent d'un message à l'autre : c'est cet identifiant
     * qui les relie.
     */
    @Column(name = "agent_session_id", length = 255)
    private String agentSessionId;

    /** Ouverture de la session courante (diagnostic ; aucune expiration automatique n'en dépend). */
    @Column(name = "agent_session_started_at")
    private OffsetDateTime agentSessionStartedAt;

    /**
     * Dernier relevé d'usage de la session courante. {@code getSessionUsage} renvoie un <b>cumul</b>
     * depuis l'ouverture : seul l'écart avec ces valeurs doit être décompté, sans quoi la même
     * consommation serait facturée à chaque tour, de plus en plus cher.
     */
    @Column(name = "agent_input_tokens", nullable = false)
    private long agentInputTokens;

    @Column(name = "agent_output_tokens", nullable = false)
    private long agentOutputTokens;

    @Column(name = "agent_active_seconds", nullable = false)
    private long agentActiveSeconds;

    /**
     * Coût cumulé de la session courante en <b>unités mineures</b> (F-36 / SF-36-02) : ce que le
     * fournisseur facture réellement (tokens au tarif du modèle servi, recherches web, temps de bac à
     * sable). Même rôle que les compteurs ci-dessus — seul l'écart avec ce relevé est décompté.
     */
    @Column(name = "agent_list_cost", nullable = false)
    private long agentListCost;

    /**
     * Demander l'autorisation avant d'exécuter une commande (F-33 / SF-33-01). Lue à l'<b>ouverture</b>
     * de session : la politique d'outils est fixée pour toute la vie de la session, une bascule ne
     * change donc pas une sandbox déjà ouverte.
     *
     * <p><b>{@code false} par défaut</b> depuis SF-73-04 (migration 077), <b>à titre temporaire et
     * sur décision du PO du 2026-09-12</b>. SF-73-02 l'avait armée quelques heures plus tôt, et le
     * raisonnement tenait : le confinement retiré (SF-73-01), la porte devenait ce qui s'interpose.
     * Mais il supposait que <b>l'invite s'affiche</b> — et elle ne s'affiche pas. Deux tours
     * consécutifs en production le même jour : « Autorisation demandée », puis « Aucune décision
     * dans le délai : commande refusée », deux fois, 247 s pour rien. Armée, la porte rendait
     * <b>toute première commande d'un projet neuf</b> impossible.</p>
     *
     * <p><b>Ce que ce défaut coûte, et qui est assumé</b> : le confinement n'existe plus depuis
     * F-73. Porte désarmée, un projet neuf exécute donc des commandes sur la machine <b>sans
     * confinement et sans confirmation</b>. Restent le journal d'audit, le coupe-circuit, et la
     * déclaration de portée au démarrage du runner. Ce n'est <b>ni la fin de F-73 ni celle de
     * l'ADR-019</b> : le défaut d'affichage (famille F-47) doit être traité, et la porte réarmée
     * ensuite.</p>
     *
     * <p>Le défaut est posé <b>ici et en base</b> (migration 077) : ici pour tout code Java qui crée
     * un projet, en base pour tout {@code INSERT} qui omettrait la colonne. Les projets
     * <b>existants</b> ne sont pas modifiés — aucune donnée n'est réécrite, y compris ceux créés
     * armés entre les deux décisions.</p>
     *
     * <p><b>Limite connue, assumée par le PO</b> : cette porte ne couvre que l'outil {@code bash}.
     * Une lecture de fichier ne demande rien.</p>
     */
    @Column(name = "agent_ask_before_bash", nullable = false)
    @Builder.Default
    private boolean agentAskBeforeBash = false;

    /**
     * Le <b>fil du tour en cours</b> sur cette instance (F-221 / SF-221-01) : le chantier dont le tour
     * relit et écrit le fil, ou {@code null} pour le fil commun. Jamais persisté : posé par la boucle
     * d'atelier sur l'instance qu'elle vient de charger, il porte le fil jusqu'aux clefs d'état du tour et
     * aux outils du parcours sans traverser quarante signatures.
     */
    @Transient
    private Integer turnChantier;

    /**
     * Le fil du tour est montré dans un <b>volet du split</b> (F-221 / SF-221-05) : ses suites se limitent à
     * son chantier. Transitoire, comme {@link #turnChantier}.
     */
    @Transient
    private boolean turnSplitView;

    /**
     * Le worktree où s'exécute le tour en cours (F-221 / SF-221-06), relatif à la racine du poste, ou
     * {@code null} : la copie principale. Transitoire ; {@link fr.claudegateway.runner.exec.RunnerTargets#of}
     * le lit pour que TOUS les outils du tour visent le worktree du chantier.
     */
    @Transient
    private String turnWorktreePath;

    /** La branche de ce worktree (F-221 / SF-221-06). Transitoire. */
    @Transient
    private String turnWorktreeBranch;

    /**
     * Le tour en cours peut-il créer le dossier du sujet s'il n'a jamais existé (F-292 / SF-292-06) ? Oui, non, ou
     * {@code null} : seulement par un outil d'écriture autorisé. Transitoire, posé par la boucle.
     */
    @Transient
    private Boolean turnFolderCreation;

    /** Un autre chantier travaille en même temps dans ce dossier sans isolation possible (F-221 / SF-221-06). */
    @Transient
    private boolean turnUnisolated;

    /**
     * Le <b>couloir hors chantier</b> est ouvert pour le tour en cours (F-274 / SF-274-01) : l'utilisateur a demandé
     * par écrit, dans ce tour, un geste qui n'appartient au plan d'aucun chantier (ou à plusieurs). La porte du
     * parcours guidé laisse alors passer ses modifications jusqu'à la fin du tour. Transitoire, jamais persisté.
     */
    @Transient
    private boolean turnOutOfPlan;

    /**
     * Les chantiers dont le tour en cours a fait avancer le plan (F-295 / SF-295-03), notés par les outils du parcours
     * qui réussissent. Transitoire, jamais persisté ; remis à zéro à l'ouverture de chaque tour.
     */
    @Transient
    private java.util.Set<Integer> turnAdvancedChantiers;

    /** Note qu'un outil du parcours vient de faire avancer le chantier {@code number} dans ce tour. */
    public void noteTurnAdvancedChantier(Integer number) {
        if (number == null || number <= 0) {
            return;
        }
        if (turnAdvancedChantiers == null) {
            turnAdvancedChantiers = new java.util.LinkedHashSet<>();
        }
        turnAdvancedChantiers.add(number);
    }

    /** Oublie les chantiers notés : un nouveau tour commence. */
    public void resetTurnAdvancedChantiers() {
        turnAdvancedChantiers = null;
    }

    /**
     * Le chantier auquel le tour en cours se rattache (F-295 / SF-295-03) : le fil du tour s'il est celui d'un chantier ;
     * sinon le chantier, s'il est UNIQUE, dont le tour a fait avancer le plan ; sinon {@code null} (fil du sujet).
     * Jamais le seul fait qu'un chantier soit ouvert.
     */
    public Integer turnAttributedChantier() {
        if (turnChantier != null) {
            return turnChantier;
        }
        return turnAdvancedChantiers != null && turnAdvancedChantiers.size() == 1
                ? turnAdvancedChantiers.iterator().next() : null;
    }

    /**
     * <b>Archivé</b> (F-292 / SF-292-02) : mis à la corbeille ({@link #mergedIntoId} nul) ou fusionné dans un autre
     * sujet. Un sujet archivé n'apparaît dans <b>aucune liste</b> ({@link WorkspaceRepository}) mais se lit toujours
     * par son identifiant : ce qui le référence (journal, pages, consommation) continue de se résoudre. {@code null}
     * — le cas de tous les sujets existants — = vivant.
     */
    @Column(name = "archived_at")
    private OffsetDateTime archivedAt;

    /**
     * Sujet <b>cible</b> d'une fusion (F-292 / SF-292-03) : ce sujet-ci n'est plus qu'une « pierre tombale » qui
     * garde sa conversation, lisible depuis la cible. {@code null} = pas fusionné.
     */
    @Column(name = "merged_into_id")
    private UUID mergedIntoId;

    /**
     * <b>Périmètre</b> du sujet, en une ou deux phrases (F-292 / SF-292-02) : ce qu'il couvre, tel que
     * l'utilisateur l'a redéfini (« couvre désormais tous les pentests »). Lu par l'aiguilleur ({@code sujets_etat}).
     * {@code null} = non défini.
     */
    @Column(name = "scope_description", length = 1000)
    private String scopeDescription;

    /** Vrai si le sujet est à la corbeille (archivé sans cible de fusion). */
    public boolean isTrashed() {
        return archivedAt != null && mergedIntoId == null;
    }

    /** Vrai si le sujet est archivé (corbeille ou fusion). */
    public boolean isArchived() {
        return archivedAt != null;
    }

    /**
     * Le tour en cours est né à la voix, sur l'écran Jarvis (F-271 / SF-271-03) : une citation de l'utilisateur y est
     * une parole transcrite (journal « dit « … » ») et un départ en autonome y exige son « oui » cité. Transitoire.
     */
    @Transient
    private boolean turnViaJarvis;
}
