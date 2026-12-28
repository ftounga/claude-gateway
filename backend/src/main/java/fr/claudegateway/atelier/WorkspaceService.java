package fr.claudegateway.atelier;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import fr.claudegateway.atelier.storage.WorkspaceStorage;
import fr.claudegateway.runner.audit.RunnerAuditRepository;
import fr.claudegateway.runner.host.HostProjectExistsException;
import fr.claudegateway.runner.host.RunnerProjectPath;

/**
 * Cœur de l'Atelier (F-28) : création d'un workspace à partir d'un zip décompressé de façon sûre
 * (zip-slip + zip-bomb), et lecture/écriture des fichiers. Isolation multi-tenant : tout accès
 * vérifie que le workspace appartient à l'utilisateur courant. Ne dépend que de
 * {@link WorkspaceStorage} (Provider Independence).
 */
@Service
public class WorkspaceService {

    /** Longueur maximale du nom d'un projet : borne de la colonne `workspaces.name`. */
    private static final int MAX_NAME_LENGTH = 255;

    /**
     * Nom du <b>terminal du poste</b> (F-74 / SF-74-01), écrit par la gateway et jamais demandé : le
     * client a déjà été nommé à la connexion du poste. Ce nom apparaît tel quel dans le relevé de
     * consommation par client (F-61), où une ligne de plus sous un client doit se lire sans
     * explication.
     */
    public static final String HOST_TERMINAL_NAME = "Terminal du poste";

    /**
     * Nom du <b>terminal Teams</b> (F-89 / SF-89-01), écrit par la gateway pour la même raison : il
     * apparaît tel quel au registre des terminaux vivants (F-70) et dans le relevé de consommation
     * par client (F-61), où « Terminal Teams » se lit sans explication.
     */
    public static final String TEAMS_TERMINAL_NAME = "Terminal Teams";

    private static final String CLAUDE_MD = "CLAUDE.md";
    private static final byte[] DEFAULT_CLAUDE_MD = ("# CLAUDE.md\n\n"
            + "Conventions et contexte de ce projet, à destination de Claude.\n"
            + "Décrivez ici l'architecture, les règles de code et ce qu'il faut savoir.\n")
            .getBytes(StandardCharsets.UTF_8);

    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceStorage storage;
    private final AtelierProperties properties;
    private final AtelierMessageRepository atelierMessageRepository;
    private final RunnerAuditRepository runnerAudit;
    private final ApplicationEventPublisher events;

    public WorkspaceService(WorkspaceRepository workspaceRepository, WorkspaceStorage storage,
            AtelierProperties properties, AtelierMessageRepository atelierMessageRepository,
            RunnerAuditRepository runnerAudit, ApplicationEventPublisher events) {
        this.workspaceRepository = workspaceRepository;
        this.storage = storage;
        this.properties = properties;
        this.atelierMessageRepository = atelierMessageRepository;
        this.runnerAudit = runnerAudit;
        this.events = events;
    }

    /**
     * Règles de permission d'outil (F-121 / SF-121-02), injectées par mutateur pour ne toucher à aucune
     * forme de constructeur ni aux tests qui en construisent une instance : {@code null} (tests
     * historiques) = rien à purger à la suppression d'un projet.
     */
    private fr.claudegateway.atelier.permission.AtelierPermissionRuleRepository permissionRuleRepository;

    /** Branche la purge des règles de permission à la suppression d'un projet (F-121 / SF-121-02). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPermissionRuleRepository(
            fr.claudegateway.atelier.permission.AtelierPermissionRuleRepository repository) {
        this.permissionRuleRepository = repository;
    }

    /**
     * Fichiers déposés d'un projet (F-115 / SF-115-01), purgés à sa suppression. Injecté par
     * mutateur (null pour les tests historiques) pour ne pas toucher au constructeur.
     */
    private fr.claudegateway.atelier.deposit.AtelierDepositedFileRepository depositedFileRepository;

    /** Branche la purge des dépôts de fichiers à la suppression d'un projet (F-115 / SF-115-01). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setDepositedFileRepository(
            fr.claudegateway.atelier.deposit.AtelierDepositedFileRepository repository) {
        this.depositedFileRepository = repository;
    }

    /**
     * Actions à faire d'un terminal (F-154 / SF-154-01), purgées à sa suppression — il n'y a pas de
     * clé étrangère, donc la purge doit être nommée. Injecté par mutateur (null pour les tests
     * historiques) pour ne pas toucher au constructeur.
     */
    private fr.claudegateway.atelier.actions.TerminalActionRepository terminalActionRepository;

    /** Branche la purge des actions du terminal à la suppression d'un projet (F-154 / SF-154-01). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTerminalActionRepository(
            fr.claudegateway.atelier.actions.TerminalActionRepository repository) {
        this.terminalActionRepository = repository;
    }

    /** Purge du registre des accès d'un terminal hébergé (F-180 / SF-180-04) ; null = formes historiques. */
    private fr.claudegateway.atelier.actions.AttentesAccountPurge attentesPurge;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAttentesPurge(fr.claudegateway.atelier.actions.AttentesAccountPurge purge) {
        this.attentesPurge = purge;
    }

    /** Consignes figées des conversations du terminal (F-305 / SF-305-02) ; null = formes historiques. */
    private FrozenSystemStore frozenSystemStore;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setFrozenSystemStore(FrozenSystemStore store) {
        this.frozenSystemStore = store;
    }

    /** Les vidéos du sujet (F-213 / SF-213-01), effacées avec lui ; null = formes historiques. */
    private fr.claudegateway.videos.VideoService videoService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setVideoService(fr.claudegateway.videos.VideoService videoService) {
        this.videoService = videoService;
    }

    /**
     * Annonce la création d'un projet (F-51 / SF-51-03).
     *
     * <p>Un seul endroit pour les trois portes d'entrée — archive, dépôt distant, projet local :
     * un quatrième chemin de création oublierait sinon d'embarquer la gouvernance par défaut, et
     * ça ne se verrait pas.</p>
     */
    private Workspace announceCreated(Workspace workspace) {
        events.publishEvent(new WorkspaceCreatedEvent(workspace.getUserId(), workspace.getId()));
        return workspace;
    }

    /** Crée un workspace à partir d'un zip (décompression sécurisée) et renvoie son résultat. */
    @Transactional
    public CreatedWorkspace create(UUID userId, String name, byte[] zipBytes) {
        Map<String, byte[]> files = extract(zipBytes);
        if (!files.containsKey(CLAUDE_MD)) {
            files.put(CLAUDE_MD, DEFAULT_CLAUDE_MD);
        }
        Workspace workspace = workspaceRepository.save(Workspace.builder()
                .userId(userId)
                .name(name == null || name.isBlank() ? "Nouveau projet" : name.trim())
                .build());
        String prefix = prefixOf(userId, workspace.getId());
        for (Map.Entry<String, byte[]> entry : files.entrySet()) {
            storage.putFile(prefix + entry.getKey(), entry.getValue(), "text/plain; charset=utf-8");
        }
        announceCreated(workspace);
        return new CreatedWorkspace(workspace, files.size());
    }

    /**
     * Crée un workspace dont les fichiers proviennent d'un <b>dépôt Git</b> (F-31 / SF-31-02) : rien
     * n'est écrit dans le stockage objet, le dépôt sera cloné par le fournisseur à l'ouverture de la
     * session (ADR-015).
     *
     * <p>Aucun {@code CLAUDE.md} n'est semé, contrairement à un import d'archive : le dépôt appartient
     * à l'utilisateur, y injecter un fichier serait une modification non demandée, qui finirait dans
     * sa pull request.</p>
     *
     * @param userId  propriétaire (isolation multi-tenant)
     * @param name    nom du projet (défaut : nom du dépôt)
     * @param repoUrl URL canonique du dépôt (déjà validée par l'appelant)
     * @param owner   propriétaire du dépôt
     * @param repo    nom du dépôt
     * @param branch  branche montée (déjà résolue par l'appelant)
     * @return le workspace créé
     */
    @Transactional
    public Workspace createFromGit(UUID userId, String name, String repoUrl, String owner, String repo,
            String branch) {
        return announceCreated(workspaceRepository.save(Workspace.builder()
                .userId(userId)
                .name(name == null || name.isBlank() ? repo : name.trim())
                .source(WorkspaceSource.GIT)
                .gitRepoUrl(repoUrl)
                .gitOwner(owner)
                .gitRepo(repo)
                .gitBranch(branch)
                .build()));
    }

    /**
     * Crée un projet dont les fichiers vivent <b>déjà sur la machine</b> de l'utilisateur
     * (F-38 / SF-38-15). Ni archive, ni dépôt, ni préfixe de stockage : rien n'est alloué de ce dont
     * on ne se servira jamais — ce qui rend le refus d'import <b>structurel</b> plutôt que défensif.
     *
     * <p>La cible d'exécution est {@code RUNNER} <b>d'emblée et sans alternative</b> (décision D3) :
     * un projet local en cible {@code SANDBOX} ouvrirait une session sur un dossier vide et laisserait
     * croire que le travail a lieu quelque part. La validation d'action est posée dans le même geste,
     * pour la même raison qu'à la bascule.</p>
     *
     * <p>Aucun chemin n'est demandé au client : un navigateur ne peut pas transmettre un chemin du
     * disque, et la gateway n'a aucune raison de connaître l'arborescence de la machine. Le dossier
     * se désigne au lancement du runner, et c'est lui qui déclare la racine de son POSTE (F-48).</p>
     */
    @Transactional
    public Workspace createLocal(UUID userId, String name) {
        String cleaned = name == null ? "" : name.trim();
        if (cleaned.isEmpty()) {
            throw new InvalidArchiveException("Nom de projet requis.");
        }
        if (cleaned.length() > MAX_NAME_LENGTH) {
            throw new InvalidArchiveException("Nom de projet trop long (255 caractères au maximum).");
        }
        return announceCreated(workspaceRepository.save(Workspace.builder()
                .userId(userId)
                .name(cleaned)
                .source(WorkspaceSource.LOCAL)
                .executionTarget(WorkspaceExecutionTarget.RUNNER)
                // La porte de confirmation est DÉSARMÉE par défaut (SF-73-04), à titre TEMPORAIRE
                // et sur décision du PO du 2026-09-12. SF-73-02 l'avait armée quelques heures plus
                // tôt ; le raisonnement tenait, mais il supposait que l'invite s'affiche — et elle
                // ne s'affiche pas (deux tours en production : « Aucune décision dans le délai »,
                // 247 s pour rien). Armée, la porte rendait toute première commande d'un projet
                // neuf impossible. Posé explicitement ici, même si l'entité porte le même défaut :
                // c'est le chemin de création du mode runner, celui que la décision vise.
                // Le journal d'audit et le coupe-circuit, eux, ne se désactivent pas.
                .agentAskBeforeBash(false)
                .build()));
    }

    /**
     * <b>Ouvre un projet sur un dossier du poste</b> (F-72 / SF-72-01) : la création et le
     * rattachement, <b>en une seule transaction</b>.
     *
     * <p>Pourquoi ensemble : avec deux appels, un échec au second laissait un projet <b>sans
     * poste</b>, portant le nom du client — exactement la seconde « entité EDENRED » que F-72
     * supprime. Ici, ou les deux sont écrits, ou rien ne l'est.</p>
     *
     * <p><b>Aucun nom n'est demandé</b> (décision D5) : le projet prend le <b>dernier segment</b> du
     * chemin, et le nom du <b>poste</b> quand c'est la racine. Le client a déjà été nommé à la
     * connexion du poste ; le redemander est la question de trop.</p>
     *
     * <p>Le runner n'a <b>pas</b> à être connecté : ouvrir un projet est une écriture en base.
     * Exiger une machine joignable empêcherait de préparer ses projets le soir pour le lendemain.
     * C'est la <b>lecture</b> des dossiers (SF-71-02) qui exige le runner, et elle a son refus.</p>
     *
     * @param hostId   poste, dont l'appartenance a <b>déjà</b> été vérifiée par l'appelant
     * @param rawPath  chemin relatif sous la racine ; {@code null} ou vide = la racine du poste
     * @param hostName nom du poste, qui sert de nom au projet quand c'est la racine
     * @throws fr.claudegateway.runner.host.InvalidProjectPathException chemin inexploitable
     * @throws fr.claudegateway.runner.host.HostProjectExistsException  dossier déjà ouvert
     */
    @Transactional
    public Workspace openOnHost(UUID userId, UUID hostId, String rawPath, String hostName) {
        String path = RunnerProjectPath.normalize(rawPath);
        // Doublon refusé (isolation : on ne lit que les projets de l'appelant). C'est le défaut
        // vécu par le PO — ouvrir deux fois le même dossier produisait deux projets du même nom.
        for (Workspace existing : listByHost(userId, hostId)) {
            String occupied = existing.getProjectPath() == null ? "" : existing.getProjectPath();
            if (occupied.equals(path)) {
                throw new HostProjectExistsException(existing.getName(), path);
            }
        }
        Workspace workspace = createLocal(userId, projectNameFor(path, hostName));
        workspace.setHostId(hostId);
        workspace.setProjectPath(path);
        return workspace;
    }

    /**
     * Nom du projet ouvert sur un dossier : le <b>dernier segment</b> du chemin, ou le nom du poste
     * à la racine. Tronqué à la borne de la colonne plutôt que refusé — un dossier au nom très long
     * est un dossier légitime, et échouer ici ferait échouer un geste que rien n'oblige à refuser.
     */
    private static String projectNameFor(String path, String hostName) {
        int slash = path.lastIndexOf('/');
        String candidate = slash < 0 ? path : path.substring(slash + 1);
        if (candidate.isBlank()) {
            candidate = hostName == null ? "" : hostName.trim();
        }
        if (candidate.isBlank()) {
            // Inatteignable en pratique : un poste porte toujours un nom non vide (SF-48-01). La
            // garde évite qu'un jour une valeur vide fasse échouer la création sur « nom requis ».
            candidate = "Projet";
        }
        return candidate.length() > MAX_NAME_LENGTH
                ? candidate.substring(0, MAX_NAME_LENGTH)
                : candidate;
    }

    /**
     * <b>Rattache</b> un projet à un poste (F-48 / SF-48-01) : la machine qui l'exécute, et le
     * chemin du projet <b>relatif à la racine</b> de cette machine.
     *
     * <p>C'est le geste qui remplace l'appairage par dossier. Le poste est appairé une fois ;
     * ouvrir un projet de plus sous sa racine ne demande plus qu'un rattachement — ni code, ni
     * runner, ni connexion supplémentaires.</p>
     *
     * <p>Le chemin est normalisé et refusé s'il sort de la racine ({@link RunnerProjectPath}). Ce
     * n'est pas la garde de sécurité : celle qui fait foi reste celle du runner (décision n° 2 du
     * cadrage, non réversible). C'est le refus d'écrire en base une valeur qu'aucun runner
     * n'accepterait.</p>
     *
     * @param hostId      poste, déjà vérifié possédé par l'appelant, ou {@code null} pour détacher
     * @param projectPath chemin relatif ; {@code null} ou vide = la racine du poste
     */
    @Transactional
    public Workspace attachToHost(UUID userId, UUID id, UUID hostId, String projectPath) {
        Workspace workspace = requireOwned(userId, id);
        requireNotJarvisThread(workspace);
        if (hostId == null) {
            workspace.setHostId(null);
            workspace.setProjectPath(null);
            return workspace;
        }
        workspace.setHostId(hostId);
        workspace.setProjectPath(RunnerProjectPath.normalize(projectPath));
        return workspace;
    }

    /**
     * <b>Projets</b> rattachés à un poste (isolation {@code user_id}).
     *
     * <p>Le <b>terminal du poste</b> (F-74 / SF-74-01) n'en fait pas partie : ce n'est pas un
     * projet. C'est ici que l'exclusion est posée, une fois, parce que les trois appelants — la
     * carte du poste, le contrôle de doublon d'{@link #openOnHost} et la garde de suppression de
     * F-69 — veulent tous les trois <b>les projets</b>.</p>
     */
    public List<Workspace> listByHost(UUID userId, UUID hostId) {
        // F-247 / SF-247-18 : le sujet dédié au relevé n'est pas un projet du poste non plus (même raisons que le
        // terminal du poste : carte, doublon sur la racine, garde de suppression du poste).
        return workspaceRepository.findByUserIdAndHostIdAndHostTerminalFalseAndTeamsTerminalFalse(
                userId, hostId).stream().filter(w -> !w.isJarvisReleve()).toList();
    }

    /**
     * <b>Le terminal du poste</b> (F-74 / SF-74-01) : celui qui existe, ou celui qu'on crée.
     *
     * <p>Ce qui manquait : le premier jour d'une mission, la racine est vide — pas de projet, donc
     * pas de terminal, donc aucun moyen de cloner un dépôt depuis le produit. Et au-delà du premier
     * jour, beaucoup de gestes n'appartiennent à aucun projet : {@code git}, un VPN,
     * {@code terraform}, l'installation d'un outil.</p>
     *
     * <p><b>Un terminal comme les autres</b> : c'est une ligne de {@code workspaces}, donc il a sa
     * conversation, son historique, ses réglages, il compte dans le plafond de quatre terminaux
     * vivants (F-70) et il suit la porte de confirmation (F-73). Rien de tout cela n'est écrit
     * ici — tout vient de ce que le terminal d'un projet fait déjà.</p>
     *
     * <p><b>Idempotent</b> : rappeler rend le même terminal. Un second terminal de poste sur la même
     * machine n'aurait aucun sens et couperait la conversation en deux.</p>
     *
     * <p>Créé par {@link #createLocal} : mêmes valeurs initiales qu'un projet local — {@code LOCAL},
     * cible {@code RUNNER}, porte de confirmation armée — et surtout <b>le même événement de
     * création</b>, donc le même héritage de gouvernance depuis le poste (F-75).</p>
     *
     * @param hostId poste, dont l'appartenance a <b>déjà</b> été vérifiée par l'appelant
     */
    @Transactional
    public Workspace openHostTerminal(UUID userId, UUID hostId) {
        return findHostTerminal(userId, hostId).orElseGet(() -> {
            Workspace terminal = createLocal(userId, HOST_TERMINAL_NAME);
            terminal.setHostId(hostId);
            // La RACINE du poste : c'est là qu'on clone, qu'on installe, qu'on configure. Depuis
            // F-73 / SF-73-01 ce chemin n'est plus une borne — c'est un dossier de départ.
            terminal.setProjectPath("");
            terminal.setHostTerminal(true);
            return terminal;
        });
    }

    /** Le terminal d'un poste, s'il a déjà été ouvert (isolation {@code user_id}). */
    public Optional<Workspace> findHostTerminal(UUID userId, UUID hostId) {
        return workspaceRepository.findFirstByUserIdAndHostIdAndHostTerminalTrue(userId, hostId);
    }

    /**
     * Supprime le terminal d'un poste s'il en a un, avec tout ce qui y pend — conversation, journal,
     * fichiers. Sans effet s'il n'y en a pas.
     *
     * <p>Appelé à la <b>suppression du poste</b> (F-69) : un terminal de poste ne désigne plus rien
     * sans sa machine, et le laisser vivre ferait une ligne orpheline qu'aucun écran ne montre.
     * Ce n'est pas une cascade sur les <b>projets</b> — ceux-là continuent de refuser la
     * suppression tant qu'ils sont là.</p>
     */
    @Transactional
    public void deleteHostTerminal(UUID userId, UUID hostId) {
        findHostTerminal(userId, hostId).ifPresent(terminal -> delete(userId, terminal.getId()));
    }

    /**
     * <b>Le terminal Teams d'un poste</b> (F-89 / SF-89-01) : celui qui existe, ou celui qu'on crée.
     *
     * <p>Le volet Teams se pilote <b>par la conversation</b> (cadrage §1) : il n'y a pas d'écran à
     * boutons, il y a un terminal où l'on parle. Celui-ci est rattaché au <b>poste</b> parce que
     * c'est là que vit le navigateur observé (F-87) : sans machine, rien à lire.</p>
     *
     * <p><b>Son propre historique</b> — et c'est tout l'intérêt d'une seconde ligne plutôt que d'un
     * mode sur le terminal du poste : les comptes rendus de réunion ne se mélangent pas aux sessions
     * de code, ni dans le fil, ni dans le rejeu, ni dans le relevé d'usage.</p>
     *
     * <p><b>Idempotent</b>, comme {@link #openHostTerminal} : rappeler rend le même terminal.</p>
     *
     * <p><b>Le droit n'est pas vérifié ici</b> : il l'est par l'appelant
     * ({@code TeamsAccessService.requireAccess()}), au même endroit que l'appartenance du poste. Un
     * service de domaine ne lit pas un abonnement.</p>
     *
     * @param hostId poste, dont l'appartenance a <b>déjà</b> été vérifiée par l'appelant
     */
    @Transactional
    public Workspace openTeamsTerminal(UUID userId, UUID hostId) {
        return findTeamsTerminal(userId, hostId).orElseGet(() -> {
            Workspace terminal = createLocal(userId, TEAMS_TERMINAL_NAME);
            terminal.setHostId(hostId);
            // La racine : il n'y a pas de projet. Ce terminal ne lit pas de fichiers, il lit Teams.
            terminal.setProjectPath("");
            terminal.setTeamsTerminal(true);
            return terminal;
        });
    }

    /** Le terminal Teams d'un poste, s'il a déjà été ouvert (isolation {@code user_id}). */
    public Optional<Workspace> findTeamsTerminal(UUID userId, UUID hostId) {
        return workspaceRepository.findFirstByUserIdAndHostIdAndTeamsTerminalTrue(userId, hostId);
    }

    /**
     * Supprime le terminal Teams d'un poste s'il en a un. Sans effet s'il n'y en a pas.
     *
     * <p>Même raison qu'en F-74 : sans sa machine, un terminal Teams ne désigne plus rien — le
     * navigateur qu'il observait n'existe plus pour le produit.</p>
     */
    @Transactional
    public void deleteTeamsTerminal(UUID userId, UUID hostId) {
        findTeamsTerminal(userId, hostId).ifPresent(terminal -> delete(userId, terminal.getId()));
    }

    /** Nom du sujet dédié au relevé d'un poste (F-247 / SF-247-18). */
    public static final String JARVIS_RELEVE_NAME = "Jarvis — relevé";

    /**
     * <b>Le sujet dédié au relevé</b> d'un poste (F-247 / SF-247-18) : celui qui existe, ou celui qu'on crée. La mise en
     * place du relevé y tourne, <b>jamais</b> dans un sujet de travail du PO (incident du 2026-11-05 : la consigne
     * d'inventaire écrite au milieu d'un tour de correctif).
     *
     * <p>Cible {@code RUNNER} sur ce poste, à la <b>racine</b> (le runner refuse un dossier de projet inexistant ; la
     * racine existe toujours, et l'inventaire est l'affaire de la machine). Idempotent ; deux créations concurrentes
     * butent sur la contrainte {@code UNIQUE} de {@code jarvis_releve_host_id}.</p>
     *
     * @param hostId poste, dont l'appartenance a <b>déjà</b> été vérifiée par l'appelant
     */
    @Transactional
    public Workspace openJarvisReleve(UUID userId, UUID hostId) {
        return findJarvisReleve(userId, hostId).orElseGet(() -> {
            Workspace subject = createLocal(userId, JARVIS_RELEVE_NAME);
            subject.setHostId(hostId);
            subject.setProjectPath("");
            subject.setJarvisReleveHostId(hostId);
            return workspaceRepository.saveAndFlush(subject);
        });
    }

    /** Le sujet dédié au relevé d'un poste, s'il existe (isolation {@code user_id}). */
    public Optional<Workspace> findJarvisReleve(UUID userId, UUID hostId) {
        if (userId == null || hostId == null) {
            return Optional.empty();
        }
        return workspaceRepository.findFirstByUserIdAndJarvisReleveHostId(userId, hostId);
    }

    /** Supprime le sujet dédié au relevé d'un poste s'il en a un (avec le poste). Sans effet sinon. */
    @Transactional
    public void deleteJarvisReleve(UUID userId, UUID hostId) {
        findJarvisReleve(userId, hostId).ifPresent(subject -> delete(userId, subject.getId()));
    }


    /**
     * Projets <b>sans poste</b> (F-71 / SF-71-01), isolation {@code user_id}.
     *
     * <p>Ce sont ceux qui vivent chez la gateway plutôt que sur une machine : dépôt GitHub, archive
     * importée, ou projet pas encore rattaché. L'accueil de la Forge les range sous un poste
     * <b>virtuel</b> — une vue, jamais une ligne en base.</p>
     */
    public List<Workspace> listWithoutHost(UUID userId) {
        // F-245 / SF-245-01 : le fil Jarvis est sans poste, mais ce n'est pas un projet « Hébergé ».
        return workspaceRepository.findByUserIdAndHostIdIsNull(userId).stream()
                .filter(w -> !w.isJarvisThread())
                .toList();
    }

    /** Message du refus d'un geste de projet sur le fil Jarvis (F-245 / SF-245-01). */
    public static final String JARVIS_THREAD_FIXED = "Le fil Jarvis ne se renomme, ne se déplace ni ne se supprime.";

    /**
     * F-245 / SF-245-01 — refuse (400) un geste de projet sur le fil Jarvis : renommer, rattacher à un poste, changer
     * de cible, supprimer depuis l'écran. La purge du compte, elle, passe par {@link #delete} sans cette garde.
     */
    public void requireNotJarvisThread(Workspace workspace) {
        if (workspace != null && workspace.isJarvisThread()) {
            throw new InvalidArchiveException(JARVIS_THREAD_FIXED);
        }
    }

    // ------------------------------------------------------------------ F-292 : gérer les sujets

    /** Durée de la corbeille (F-292 / SF-292-02, décision D1) : au-delà, la purge définitive F-69 s'applique. */
    public static final int TRASH_RETENTION_DAYS = 30;

    /**
     * Refuse (400) un geste de gestion de sujet sur ce qui n'est pas un <b>sujet du poste</b> : terminal du poste,
     * terminal Teams, sujet du relevé, fil Jarvis, projet sans poste.
     */
    public void requireHostSubject(Workspace workspace) {
        if (workspace == null || workspace.getHostId() == null || workspace.isHostTerminal()
                || workspace.isTeamsTerminal() || workspace.isJarvisReleve() || workspace.isJarvisThread()) {
            throw new InvalidArchiveException("Seul un sujet d'un poste se gère ainsi (pas un terminal).");
        }
    }

    /**
     * Met un sujet à la <b>corbeille</b> (F-292 / SF-292-02) : il disparaît de toutes les listes ; sa conversation,
     * ses attentes, ses chantiers restent en base, intacts, restaurables pendant {@link #TRASH_RETENTION_DAYS} jours.
     * Rien n'est envoyé au poste : son dossier n'est pas touché (règle F-69).
     */
    @Transactional
    public Workspace trash(UUID userId, UUID id) {
        Workspace workspace = requireOwned(userId, id);
        requireHostSubject(workspace);
        if (workspace.isArchived()) {
            throw new InvalidArchiveException("Ce sujet est déjà archivé.");
        }
        workspace.setArchivedAt(OffsetDateTime.now());
        return workspaceRepository.save(workspace);
    }

    /**
     * Sort un sujet de la corbeille (F-292 / SF-292-02). Refusé si un sujet vivant occupe désormais le même dossier
     * du poste — jamais deux sujets sur un dossier.
     *
     * @throws HostProjectExistsException le dossier est repris par un autre sujet
     */
    @Transactional
    public Workspace restore(UUID userId, UUID id) {
        Workspace workspace = requireOwned(userId, id);
        if (!workspace.isTrashed()) {
            throw new InvalidArchiveException("Ce sujet n'est pas à la corbeille.");
        }
        String path = workspace.getProjectPath() == null ? "" : workspace.getProjectPath();
        for (Workspace live : listByHost(userId, workspace.getHostId())) {
            if (path.equals(live.getProjectPath() == null ? "" : live.getProjectPath())) {
                throw new HostProjectExistsException(live.getName(), path);
            }
        }
        workspace.setArchivedAt(null);
        return workspaceRepository.save(workspace);
    }

    /** La corbeille d'un poste (F-292 / SF-292-02), isolation {@code user_id}. */
    public List<Workspace> trashOfHost(UUID userId, UUID hostId) {
        return workspaceRepository.findTrashOfHost(userId, hostId);
    }

    /**
     * Renomme un sujet <b>et</b> repointe son dossier (F-292 / SF-292-02) — le déplacement sur le poste est fait
     * AVANT par l'appelant. Refusé si un autre sujet vivant du poste occupe déjà ce dossier.
     *
     * @param newPath chemin relatif du nouveau dossier, ou {@code null} pour ne changer que l'étiquette
     */
    @Transactional
    public Workspace renameSubject(UUID userId, UUID id, String newName, String newPath) {
        Workspace workspace = requireOwned(userId, id);
        requireHostSubject(workspace);
        if (newPath != null) {
            String path = RunnerProjectPath.normalize(newPath);
            for (Workspace live : listByHost(userId, workspace.getHostId())) {
                if (!live.getId().equals(id) && path.equals(live.getProjectPath() == null ? "" : live.getProjectPath())) {
                    throw new HostProjectExistsException(live.getName(), path);
                }
            }
            workspace.setProjectPath(path);
        }
        return renameWorkspace(userId, id, newName);
    }

    /** Redéfinit le périmètre d'un sujet (F-292 / SF-292-02) ; vide = effacé. */
    @Transactional
    public Workspace setScope(UUID userId, UUID id, String scope) {
        Workspace workspace = requireOwned(userId, id);
        requireHostSubject(workspace);
        String trimmed = scope == null ? "" : scope.strip();
        if (trimmed.length() > 1000) {
            throw new InvalidArchiveException("Le périmètre est trop long (1 000 caractères au plus).");
        }
        workspace.setScopeDescription(trimmed.isEmpty() ? null : trimmed);
        return workspaceRepository.save(workspace);
    }

    /**
     * Purge <b>définitive</b> des sujets archivés d'un poste (F-292 / SF-292-02) — à la suppression du poste, pour
     * qu'aucune ligne ne survive à sa machine. Passe par {@link #delete} (chemin F-69).
     */
    @Transactional
    public void purgeArchivedOfHost(UUID userId, UUID hostId) {
        for (Workspace archived : workspaceRepository.findAllIncludingArchived(userId)) {
            if (archived.isArchived() && hostId.equals(archived.getHostId())
                    && workspaceRepository.existsById(archived.getId())) {
                delete(userId, archived.getId());
            }
        }
    }

    /**
     * Fait d'un sujet fusionné une <b>pierre tombale</b> (F-292 / SF-292-03, décision D3) : archivé, avec sa cible.
     * Sa conversation reste sur sa ligne (rejeu et cache intacts), lisible depuis la cible. Les sujets déjà fusionnés
     * dans la source sont repointés sur la cible : la chaîne est aplatie, jamais plus d'un saut.
     */
    @Transactional
    public Workspace markMerged(UUID userId, UUID sourceId, UUID targetId) {
        Workspace source = requireOwned(userId, sourceId);
        Workspace target = requireOwned(userId, targetId);
        requireHostSubject(source);
        requireHostSubject(target);
        if (sourceId.equals(targetId) || target.isArchived()) {
            throw new InvalidArchiveException("La cible d'une fusion doit être un autre sujet, vivant.");
        }
        for (Workspace earlier : workspaceRepository.findByUserIdAndMergedIntoIdOrderByArchivedAtAsc(userId, sourceId)) {
            earlier.setMergedIntoId(targetId);
            workspaceRepository.save(earlier);
        }
        source.setArchivedAt(OffsetDateTime.now());
        source.setMergedIntoId(targetId);
        return workspaceRepository.save(source);
    }

    /** Le sujet possédé, s'il existe (F-292 / SF-292-03) — jamais celui d'un autre compte. */
    public Optional<Workspace> findOwned(UUID userId, UUID id) {
        return id == null ? Optional.empty() : workspaceRepository.findByIdAndUserId(id, userId);
    }

    /** Les historiques repris par {@code targetId} (F-292 / SF-292-03), isolation {@code user_id}. */
    public List<Workspace> mergedInto(UUID userId, UUID targetId) {
        return workspaceRepository.findByUserIdAndMergedIntoIdOrderByArchivedAtAsc(userId, targetId);
    }

    /** Les historiques repris des sujets d'un poste (F-292 / SF-292-03), isolation {@code user_id}. */
    public List<Workspace> mergedOfHost(UUID userId, UUID hostId) {
        return hostId == null ? List.of() : workspaceRepository.findMergedOfHost(userId, hostId);
    }

    /** Workspaces de l'utilisateur (isolation {@code user_id}). */
    public List<Workspace> list(UUID userId) {
        return workspaceRepository.findByUserIdOrderByCreatedAtDesc(userId);
    }

    /** Workspace possédé par l'utilisateur, ou 404. */
    public Workspace requireOwned(UUID userId, UUID id) {
        return workspaceRepository.findByIdAndUserId(id, userId)
                .orElseThrow(() -> new WorkspaceNotFoundException("Workspace introuvable : " + id));
    }

    /** Arborescence : chemins relatifs des fichiers du workspace, triés. */
    public List<String> tree(UUID userId, UUID id) {
        requireOwned(userId, id);
        String prefix = prefixOf(userId, id);
        List<String> paths = new ArrayList<>();
        for (String key : storage.listKeys(prefix)) {
            paths.add(key.substring(prefix.length()));
        }
        paths.sort(String::compareTo);
        return paths;
    }

    /** Contenu texte d'un fichier du workspace. */
    public String readFile(UUID userId, UUID id, String path) {
        requireOwned(userId, id);
        String rel = normalizeRelPath(path);
        byte[] content = storage.getFile(prefixOf(userId, id) + rel)
                .orElseThrow(() -> new WorkspaceNotFoundException("Fichier introuvable : " + rel));
        return new String(content, StandardCharsets.UTF_8);
    }

    /**
     * Octets bruts d'un fichier du workspace (F-109 / SF-109-06) : pour une pièce jointe binaire — une image
     * d'une page publiée depuis un projet hébergé. Sous la même isolation {@code user_id} que {@link #readFile}.
     */
    public byte[] readFileBytes(UUID userId, UUID id, String path) {
        requireOwned(userId, id);
        String rel = normalizeRelPath(path);
        return storage.getFile(prefixOf(userId, id) + rel)
                .orElseThrow(() -> new WorkspaceNotFoundException("Fichier introuvable : " + rel));
    }

    /** Écrit (ou remplace) le contenu texte d'un fichier du workspace. */
    @Transactional
    public void writeFile(UUID userId, UUID id, String path, String content) {
        // Les fichiers d'un projet local vivent sur la machine : les écrire ici créerait une seconde
        // vérité, exactement ce que SF-31-12/13 a coûté trois subfeatures à résoudre sur les projets
        // Git. Refus AVANT toute écriture (F-38 / SF-38-15).
        if (requireOwned(userId, id).isLocal()) {
            throw new LocalWorkspaceException(
                    "Ce projet vit sur votre machine : ses fichiers s'écrivent par le runner, pas ici.");
        }
        Workspace workspace = requireOwned(userId, id);
        String rel = normalizeRelPath(path);
        byte[] bytes = (content == null ? "" : content).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > properties.maxFileBytes()) {
            throw new InvalidArchiveException("Fichier trop volumineux.");
        }
        storage.putFile(prefixOf(userId, id) + rel, bytes, "text/plain; charset=utf-8");
        workspaceRepository.save(workspace); // rafraîchit updated_at
    }

    /**
     * Dépose un fichier <b>binaire</b> dans le workspace hébergé, sous {@code entrees/} (F-115 /
     * SF-115-01). Contrairement à {@link #writeFile}, le contenu n'est pas du texte : les octets bruts
     * (png, zip, mp4…) sont écrits tels quels, avec leur type de média. Le nom est déjà assaini par
     * l'appelant (basename seul, sans séparateur) ; le chemin cible est <b>toujours</b> {@code entrees/
     * &lt;nom&gt;}, jamais ailleurs. Aucun filtre de type (F-85 vise l'upload documentaire, pas le dépôt).
     *
     * @return le chemin relatif déposé ({@code entrees/<nom>}), tel que l'agent le lira
     */
    /**
     * Noms des fichiers présents sous {@code entrees/} d'un workspace hébergé possédé (F-201 /
     * SF-201-01) : un nouveau dépôt ne doit jamais les écraser. Isolation d'abord ; un projet-machine
     * n'a rien dans le stockage objet, la liste est alors vide.
     */
    public List<String> depositedHostedNames(UUID userId, UUID id) {
        requireOwned(userId, id);
        String prefix = prefixOf(userId, id) + "entrees/";
        List<String> names = new ArrayList<>();
        for (String key : storage.listKeys(prefix)) {
            String rest = key.substring(prefix.length());
            if (!rest.isEmpty() && rest.indexOf('/') < 0) {
                names.add(rest);
            }
        }
        return names;
    }

    @Transactional
    public String depositHostedFile(UUID userId, UUID id, String sanitizedName, byte[] bytes,
            String contentType) {
        Workspace workspace = requireOwned(userId, id);
        // Un projet exécuté sur la machine dépose par le runner, pas dans le stockage objet
        // (qui est vide par construction pour une cible RUNNER). L'aiguillage est fait par l'appelant ;
        // ce garde-fou empêche une écriture hébergée pour un projet-machine.
        if (workspace.isRunnerTarget()) {
            throw new LocalWorkspaceException(
                    "Ce projet s'exécute sur votre machine : le dépôt passe par le runner.");
        }
        String rel = "entrees/" + sanitizedName;
        storage.putFile(prefixOf(userId, id) + rel, bytes,
                contentType == null || contentType.isBlank() ? "application/octet-stream" : contentType);
        workspaceRepository.save(workspace); // rafraîchit updated_at
        return rel;
    }

    /**
     * Renomme le projet (F-28 / SF-28-16). Isolation d'abord, comme tout accès à un workspace.
     *
     * <p>Le renommage ne touche <b>que</b> l'étiquette : ni les fichiers (rangés sous l'identifiant du
     * workspace, jamais sous son nom), ni la session sandbox, ni l'historique de conversation.</p>
     *
     * @param userId utilisateur propriétaire (isolation)
     * @param id     workspace à renommer
     * @param name   nouveau nom ; élagué, refusé s'il est vide ou trop long
     * @return le workspace renommé
     * @throws InvalidArchiveException si le nom est vide ou dépasse la longueur de la colonne
     */
    @Transactional
    public Workspace renameWorkspace(UUID userId, UUID id, String name) {
        Workspace workspace = requireOwned(userId, id);
        requireNotJarvisThread(workspace);
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty()) {
            throw new InvalidArchiveException("Le nom du projet ne peut pas être vide.");
        }
        if (trimmed.length() > MAX_NAME_LENGTH) {
            throw new InvalidArchiveException("Le nom du projet est trop long (255 caractères au plus).");
        }
        workspace.setName(trimmed);
        return workspaceRepository.save(workspace);
    }

    /**
     * Change la <b>cible d'exécution</b> du projet (F-38 / SF-38-05, décision D1) : {@code SANDBOX}
     * (historique) ou {@code RUNNER} (machine de l'utilisateur). Isolation d'abord, comme tout accès.
     *
     * <p>La cible est une dimension <b>indépendante de la source</b> : un dépôt Git travaillé sur la
     * machine de l'utilisateur est un couple {@code GIT} + {@code RUNNER} légitime. Aucun fichier
     * n'est déplacé : basculer la cible change <b>où</b> les outils s'exécutent, pas où le projet a
     * été importé.</p>
     *
     * @param userId propriétaire (isolation)
     * @param id     workspace visé
     * @param target nouvelle cible, obligatoire
     * @return le workspace à jour
     */
    @Transactional
    public Workspace setExecutionTarget(UUID userId, UUID id, WorkspaceExecutionTarget target) {
        Workspace workspace = requireOwned(userId, id);
        requireNotJarvisThread(workspace);
        if (target == null) {
            throw new InvalidArchiveException("Cible d'exécution requise.");
        }
        // Un projet local n'existe que sur la machine (F-38 / SF-38-15, D3) : le bac à sable n'a pas
        // ce dossier, et une session s'y ouvrirait vide. Un refus vaut mieux qu'une bascule qui ment.
        if (workspace.isLocal() && target != WorkspaceExecutionTarget.RUNNER) {
            throw new LocalWorkspaceException(
                    "Ce projet vit sur votre machine : il s'exécute par le runner, pas dans le bac à sable.");
        }
        workspace.setExecutionTarget(target);
        // La bascule ne touche PLUS au réglage « demander avant d'exécuter » (F-47 / SF-47-04).
        // La décision D7 (F-38 / SF-38-08) l'armait à chaque passage en cible RUNNER ; son motif —
        // `always_allow` acceptable dans un conteneur jetable, pas sur une vraie machine — est
        // précisément celui que le PO a tranché dans l'autre sens le 2026-09-10. La laisser en
        // place rendrait le nouveau défaut inopérant dès la première bascule, et réarmerait la
        // porte DANS LE DOS d'un utilisateur qui l'avait éteinte — au retour d'un coupe-circuit,
        // qui repasse le projet en SANDBOX puis, au ré-appairage, en RUNNER.
        return workspaceRepository.save(workspace);
    }

    /**
     * Supprime le projet <b>côté gateway, et uniquement là</b> (F-69) : les fichiers du stockage
     * objet de la gateway, la <b>conversation</b>, les <b>réglages</b> de gouvernance, le
     * <b>journal</b> du runner, puis la ligne du projet.
     *
     * <p><b>Le dossier sur la machine de l'utilisateur n'est jamais touché</b>, et il ne peut pas
     * l'être : aucune ligne de cette méthode n'ouvre le canal runner, n'émet de commande ni ne lit
     * un chemin de machine. Le {@code project_path} du projet n'est pas relu. C'est une limite de
     * périmètre tranchée par le PO — supprimer les fichiers d'un client depuis une application web
     * serait irréversible et illégitime — et l'écran l'écrit avant de demander confirmation.</p>
     *
     * <p>Les messages ont été ajoutés par SF-11-03 : sans eux, l'historique des sessions d'agent
     * survivait à son workspace, sans plus aucun moyen d'y accéder ni de le purger. Les
     * <b>activations de gouvernance</b> (F-51 / SF-51-02) suivent la même règle et pour la même
     * raison : elles ne désignent plus rien une fois le projet parti. Le <b>journal du runner</b>
     * (F-69 / SF-69-01) la suit à son tour : il porte des commandes exécutées et des chemins lus,
     * et sa seule lecture était celle d'un projet qui n'existe plus.</p>
     *
     * <p><b>Ce qui ne part pas</b> : {@code usage_turns}, le relevé de consommation par tour
     * (F-61). Ce sont des pièces de facturation — la dépense a eu lieu — et
     * {@code UsageByClientService} sait déjà nommer « supprimé » un projet absent. Les effacer
     * ferait rétrécir une consommation déjà facturée.</p>
     *
     * <p><b>Si le stockage n'efface pas tout</b> (F-79) : {@code deletePrefix} lève, la transaction
     * est annulée, et le projet — sa conversation, son journal, sa ligne — <b>reste en base</b>.
     * C'est voulu : un projet dont il reste des fichiers doit rester supprimable, et un second
     * passage n'aura plus que le reliquat à traiter. Le client reçoit un message qui dit combien de
     * fichiers sont partis et combien restent, jamais un 500 muet.</p>
     */
    @Transactional
    public void delete(UUID userId, UUID id) {
        Workspace workspace = requireOwned(userId, id);
        // F-292 / SF-292-03 : les historiques repris par ce sujet (pierres tombales d'une fusion) partent avec lui —
        // jamais de ligne qui pointe vers une cible disparue.
        for (Workspace merged : workspaceRepository.findByUserIdAndMergedIntoIdOrderByArchivedAtAsc(userId, id)) {
            if (!merged.getId().equals(id)) {
                delete(userId, merged.getId());
            }
        }
        storage.deletePrefix(prefixOf(userId, id));
        // Les IMAGES DES MOMENTS d'un terminal Teams (F-89 / SF-89-02, décision D2) : elles vivent
        // avec le compte rendu et s'en vont avec lui. Elles sont hors du préfixe des fichiers de
        // projet — un terminal Teams n'a pas d'arborescence —, donc il faut les nommer. Sans effet
        // sur un projet ordinaire, qui n'en a aucune.
        storage.deletePrefix(
                fr.claudegateway.teams.block.TeamsMomentImageService.prefixOf(userId, id));
        // Les CAPTURES DE PREUVE (F-212 / SF-212-03) : elles s'en vont avec le terminal, hors du
        // préfixe des fichiers de projet ; leurs lignes suivent par cascade sur workspace_id.
        storage.deletePrefix(fr.claudegateway.atelier.proof.ProofCaptureService.prefixOf(userId, id));
        // F-278 / SF-278-01 : les APERÇUS DES GALERIES s'en vont avec le terminal (aucune ligne en base).
        storage.deletePrefix(fr.claudegateway.atelier.gallery.GalleryService.prefixOf(userId, id));
        // F-237 / SF-237-03 : les SCHÉMAS CONSERVÉS du sujet, hors du préfixe des fichiers de projet ; leurs lignes
        // suivent par cascade sur workspace_id.
        storage.deletePrefix(fr.claudegateway.diagrams.DiagramRenderService.prefixOf(userId, id));
        // F-281 / SF-281-01 : les DOCUMENTS GÉNÉRÉS du sujet (PDF, Word, Excel), hors du préfixe des fichiers de
        // projet ; leurs lignes suivent par cascade sur workspace_id.
        storage.deletePrefix(fr.claudegateway.atelier.documents.GeneratedDocumentService.prefixOf(userId, id));
        // F-213 / SF-213-01 : les vidéos et séries du sujet, objets puis lignes. Un effacement incomplet lève
        // et annule la suppression (F-79), comme les fichiers du projet.
        if (videoService != null) {
            videoService.deleteWorkspace(userId, id);
        }
        atelierMessageRepository.deleteByWorkspaceId(id);
        // Plus aucune activation de gouvernance à purger ici : depuis F-75, elles vivent sur le
        // POSTE, et supprimer un dossier ne doit surtout pas éteindre la gouvernance de la machine.
        runnerAudit.deleteByUserIdAndWorkspaceId(userId, id);
        // F-121 / SF-121-02 : les règles de permission d'outil de ce projet s'en vont avec lui.
        // Injecté par mutateur (null pour les tests historiques) pour ne pas toucher au constructeur.
        if (permissionRuleRepository != null) {
            permissionRuleRepository.deleteByUserIdAndWorkspaceId(userId, id);
        }
        // F-115 / SF-115-01 : les fichiers déposés dans ce terminal s'en vont avec lui.
        if (depositedFileRepository != null) {
            depositedFileRepository.deleteByWorkspaceId(id);
        }
        // F-154 / SF-154-01 : les actions à faire nées dans ce terminal s'en vont avec lui. Une
        // action orpheline réapparaîtrait dans le regroupement du terminal racine sans plus avoir
        // de terminal où la traiter.
        if (terminalActionRepository != null) {
            terminalActionRepository.purgeWorkspace(userId, id);
        }
        // F-180 / SF-180-04 : le registre d'un terminal hébergé n'a plus de portée sans lui.
        if (attentesPurge != null) {
            attentesPurge.purgeHostedWorkspace(userId, id);
        }
        // F-305 / SF-305-02 : la consigne figée porte les règles du client, elle s'en va avec le terminal.
        if (frozenSystemStore != null) {
            frozenSystemStore.deleteByWorkspace(userId, id);
        }
        workspaceRepository.delete(workspace);
    }

    /**
     * Supprime un fichier du workspace. Isolation d'abord ({@code user_id}), puis mêmes garde-fous de
     * chemin que la lecture/écriture. Un fichier inexistant lève la même exception « fichier
     * introuvable » que {@link #readFile}.
     */
    @Transactional
    public void deleteFile(UUID userId, UUID id, String path) {
        Workspace workspace = requireOwned(userId, id);
        String rel = normalizeRelPath(path);
        String key = prefixOf(userId, id) + rel;
        if (storage.getFile(key).isEmpty()) {
            throw new WorkspaceNotFoundException("Fichier introuvable : " + rel);
        }
        storage.deleteFile(key);
        workspaceRepository.save(workspace); // rafraîchit updated_at
    }

    /**
     * Renomme (déplace) un fichier du workspace : lit {@code from} (404 si absent), écrit son contenu
     * sous {@code to} (validé par les garde-fous d'écriture), puis supprime {@code from}. Réutilise la
     * logique interne ({@link #readFile}/{@link #writeFile}/{@link #deleteFile}) — aucun garde-fou
     * dupliqué. Un renommage vers la même destination est un no-op sûr (pas d'auto-suppression).
     */
    @Transactional
    public void renameFile(UUID userId, UUID id, String from, String to) {
        requireOwned(userId, id);
        String fromRel = normalizeRelPath(from);
        String toRel = normalizeRelPath(to);
        String content = readFile(userId, id, from);
        writeFile(userId, id, to, content);
        if (!fromRel.equals(toRel)) {
            deleteFile(userId, id, from);
        }
    }

    /**
     * Exporte le workspace entier en archive {@code .zip} (en mémoire). Chaque fichier devient une
     * entrée dont le nom est son chemin relatif (sans le préfixe de stockage) : round-trip cohérent
     * avec {@link #extract} (une réimportation redonne les mêmes chemins).
     */
    public byte[] exportZip(UUID userId, UUID id) {
        requireOwned(userId, id);
        String prefix = prefixOf(userId, id);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(out)) {
            for (String key : storage.listKeys(prefix)) {
                String rel = key.substring(prefix.length());
                byte[] content = storage.getFile(key).orElse(new byte[0]);
                zos.putNextEntry(new ZipEntry(rel));
                zos.write(content);
                zos.closeEntry();
            }
        } catch (IOException ex) {
            throw new InvalidArchiveException("Export de l'archive impossible.");
        }
        return out.toByteArray();
    }

    // ---------------------------------------------------------------- helpers

    private String prefixOf(UUID userId, UUID workspaceId) {
        return properties.prefix() + userId + "/" + workspaceId + "/";
    }

    /**
     * Décompresse le zip en un dictionnaire {chemin relatif -> contenu}, en appliquant les garde-fous :
     * zip-slip (entrée hors racine ignorée), zip-bomb (plafonds nb d'entrées / taille par fichier /
     * taille totale, mesurés sur les octets réellement lus). Dossiers et fichiers vides ignorés.
     */
    private Map<String, byte[]> extract(byte[] zipBytes) {
        if (zipBytes == null || zipBytes.length == 0) {
            throw new InvalidArchiveException("Archive vide.");
        }
        Map<String, byte[]> files = new LinkedHashMap<>();
        long total = 0;
        int count = 0;
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                try {
                    if (entry.isDirectory()) {
                        continue;
                    }
                    String rel = safeRelativeOrNull(entry.getName());
                    if (rel == null) {
                        continue; // zip-slip ou chemin invalide : ignoré
                    }
                    if (++count > properties.maxEntries()) {
                        throw new InvalidArchiveException("Archive trop volumineuse (trop de fichiers).");
                    }
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buffer = new byte[8192];
                    long fileBytes = 0;
                    int read;
                    while ((read = zis.read(buffer)) != -1) {
                        fileBytes += read;
                        total += read;
                        if (fileBytes > properties.maxFileBytes()) {
                            throw new InvalidArchiveException("Un fichier de l'archive est trop volumineux.");
                        }
                        if (total > properties.maxTotalBytes()) {
                            throw new InvalidArchiveException("Archive décompressée trop volumineuse.");
                        }
                        out.write(buffer, 0, read);
                    }
                    if (out.size() > 0) {
                        files.put(rel, out.toByteArray());
                    }
                } finally {
                    zis.closeEntry();
                }
            }
        } catch (IOException ex) {
            throw new InvalidArchiveException("Archive illisible.");
        }
        return files;
    }

    /**
     * Chemin relatif sûr (ou {@code null} si à ignorer). Refuse toute traversée ({@code ..}) et tout
     * chemin absolu ; normalise les séparateurs et supprime les segments {@code .}.
     */
    private String safeRelativeOrNull(String name) {
        if (name == null) {
            return null;
        }
        String normalized = name.replace('\\', '/').trim();
        if (normalized.isEmpty() || normalized.startsWith("/")) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        for (String segment : normalized.split("/")) {
            if (segment.isEmpty() || segment.equals(".")) {
                continue;
            }
            if (segment.equals("..")) {
                return null; // zip-slip
            }
            parts.add(segment);
        }
        return parts.isEmpty() ? null : String.join("/", parts);
    }

    /** Comme {@link #safeRelativeOrNull} mais lève 400 si le chemin est invalide (endpoints fichier). */
    private String normalizeRelPath(String path) {
        String rel = safeRelativeOrNull(path);
        if (rel == null) {
            throw new InvalidFilePathException("Chemin de fichier invalide.");
        }
        return rel;
    }

    /** Résultat d'une création de workspace. */
    public record CreatedWorkspace(Workspace workspace, int fileCount) {
    }
}
