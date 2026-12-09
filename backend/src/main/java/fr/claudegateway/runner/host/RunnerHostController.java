package fr.claudegateway.runner.host;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import fr.claudegateway.atelier.AtelierAccessService;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceService;
import fr.claudegateway.atelier.dto.WorkspaceDetailResponse;
import fr.claudegateway.auth.CurrentUser;
import fr.claudegateway.runner.RunnerKillSwitchService;
import fr.claudegateway.runner.RunnerPairingService;
import fr.claudegateway.runner.RunnerPairingService.PairingCode;
import fr.claudegateway.runner.RunnerStatusService;
import fr.claudegateway.runner.RunnerTokenService;
import fr.claudegateway.runner.browse.RunnerHostFolderBrowser;
import fr.claudegateway.runner.dto.PairingCodeResponse;
import fr.claudegateway.runner.dto.RunnerKillResponse;
import fr.claudegateway.runner.dto.RunnerStatusResponse;
import fr.claudegateway.runner.dto.RunnerTokenResponse;
import fr.claudegateway.runner.host.dto.HostFoldersResponse;
import fr.claudegateway.runner.host.dto.HostMissionRequest;
import fr.claudegateway.runner.host.dto.HostProjectRequest;
import fr.claudegateway.runner.host.dto.HostSpacesResponse;
import fr.claudegateway.runner.host.dto.RunnerHostOverviewResponse;
import fr.claudegateway.runner.host.dto.RunnerHostRequest;
import fr.claudegateway.runner.host.dto.RunnerHostResponse;
import fr.claudegateway.teams.TeamsAccessService;
import jakarta.validation.Valid;

/**
 * Gestion des <b>postes</b> d'un utilisateur (F-48 / SF-48-01) : créer une machine, l'appairer
 * <b>une seule fois</b>, voir son état, révoquer ses jetons, la couper.
 *
 * <p>Ces endpoints sont <b>JWT</b> (chaîne principale). Le runner est <b>commun aux deux espaces</b>
 * (F-107 / SF-107-07) : postes, appairage, statut, coupe-circuit et terminal Teams sont gardés par le
 * droit Forge <b>ou</b> Vigie ; dossiers, projets et terminal du poste restent à la Forge. Ils vivent
 * sous {@code /runner-hosts/**} — volontairement <b>hors</b> du préfixe {@code /runner/**}, qui est
 * la chaîne du protocole runner et refuse tout ce qui n'y est pas explicitement listé :
 * un jeton runner n'y donne aucun droit, et un JWT utilisateur n'ouvre aucun canal d'exécution.</p>
 *
 * <p>L'identité vient du {@link CurrentUser}, jamais d'un paramètre.</p>
 */
@RestController
@RequestMapping("/runner-hosts")
public class RunnerHostController {

    private final RunnerHostService hostService;
    private final RunnerHostOverviewService overviewService;
    private final RunnerPairingService pairingService;
    private final RunnerTokenService tokenService;
    private final RunnerStatusService statusService;
    private final RunnerKillSwitchService killSwitchService;
    private final WorkspaceService workspaceService;
    private final RunnerHostFolderBrowser folderBrowser;
    private final AtelierAccessService atelierAccess;
    /** Droit du volet Teams (F-89 / SF-89-01) : sans lui, le terminal Teams n'existe pas. */
    private final TeamsAccessService teamsAccess;
    /** Les espaces d'un client (F-106 / SF-106-01). */
    private final HostSpaceService spaceService;
    /** Journal de diagnostic du runner (F-132 / SF-132-02). */
    private final fr.claudegateway.runner.diag.RunnerDiagService diagService;
    /** Réglage du niveau de diagnostic d'un poste (F-132 / SF-132-05). */
    private final fr.claudegateway.runner.diag.RunnerDiagControlService diagControlService;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;
    private final CurrentUser currentUser;

    public RunnerHostController(RunnerHostService hostService,
            RunnerHostOverviewService overviewService, RunnerPairingService pairingService,
            RunnerTokenService tokenService, RunnerStatusService statusService,
            RunnerKillSwitchService killSwitchService, WorkspaceService workspaceService,
            RunnerHostFolderBrowser folderBrowser, AtelierAccessService atelierAccess,
            TeamsAccessService teamsAccess, HostSpaceService spaceService,
            fr.claudegateway.runner.diag.RunnerDiagService diagService,
            fr.claudegateway.runner.diag.RunnerDiagControlService diagControlService,
            com.fasterxml.jackson.databind.ObjectMapper objectMapper, CurrentUser currentUser) {
        this.hostService = hostService;
        this.overviewService = overviewService;
        this.pairingService = pairingService;
        this.tokenService = tokenService;
        this.statusService = statusService;
        this.killSwitchService = killSwitchService;
        this.workspaceService = workspaceService;
        this.folderBrowser = folderBrowser;
        this.atelierAccess = atelierAccess;
        this.teamsAccess = teamsAccess;
        this.spaceService = spaceService;
        this.diagService = diagService;
        this.diagControlService = diagControlService;
        this.objectMapper = objectMapper;
        this.currentUser = currentUser;
    }

    /**
     * Crée un poste au nom libre, <b>dans un espace</b> (F-106 / SF-106-01) : la Forge par défaut, la
     * Vigie quand on connecte un client depuis la Vigie — il n'apparaît alors pas dans la Forge.
     */
    @PostMapping
    public RunnerHostResponse create(@Valid @RequestBody RunnerHostRequest request) {
        atelierAccess.requireRunnerAccess();
        ClientSpace space = ClientSpace.parse(request.space());
        requireSpaceRight(space);
        UUID userId = currentUser.requireId();
        RunnerHost host = spaceService.createHost(userId, request.name(), space);
        return RunnerHostResponse.from(host, false);
    }

    /**
     * <b>Les espaces de chaque client</b> (F-106 / SF-106-01) : la liste d'où l'écran propose
     * « activer dans la Vigie » ou « activer dans la Forge ». Déclarée avant {@code /{hostId}} par
     * lisibilité, comme {@code /overview}.
     */
    @GetMapping("/spaces")
    public List<HostSpacesResponse> spaces() {
        atelierAccess.requireRunnerAccess();
        UUID userId = currentUser.requireId();
        var byHost = spaceService.spacesByHost(userId);
        return hostService.list(userId).stream()
                .map(host -> HostSpacesResponse.from(host,
                        HostSpaceService.spacesIn(byHost, host.getId())))
                .toList();
    }

    /**
     * <b>Active un client dans un espace</b> (F-106 / SF-106-01). Aucun appairage : le poste est le
     * même, il devient visible dans cet espace. Idempotent.
     */
    @PutMapping("/{hostId}/spaces/{space}")
    public HostSpacesResponse activateSpace(@PathVariable UUID hostId, @PathVariable String space) {
        atelierAccess.requireRunnerAccess();
        ClientSpace target = ClientSpace.parse(space);
        requireSpaceRight(target);
        UUID userId = currentUser.requireId();
        var spaces = spaceService.activate(userId, hostId, target);
        return HostSpacesResponse.from(hostService.requireOwned(userId, hostId), spaces);
    }

    /**
     * <b>Retire un client d'un espace</b> (F-106 / SF-106-01). Rien n'est supprimé ailleurs : projets,
     * terminaux, Radar et jetons restent. Aucun droit d'option exigé — on ne demande pas de reprendre
     * un abonnement pour ranger. Le dernier espace ne se retire pas (409).
     */
    @DeleteMapping("/{hostId}/spaces/{space}")
    public HostSpacesResponse removeSpace(@PathVariable UUID hostId, @PathVariable String space) {
        atelierAccess.requireRunnerAccess();
        ClientSpace target = ClientSpace.parse(space);
        UUID userId = currentUser.requireId();
        var spaces = spaceService.remove(userId, hostId, target);
        return HostSpacesResponse.from(hostService.requireOwned(userId, hostId), spaces);
    }

    /**
     * L'espace visé exige <b>son</b> droit (F-107 / SF-107-07) : la garde runner a laissé passer un compte
     * Forge ou Vigie ; créer, activer ou regarder dans un espace demande cet espace-là.
     */
    private void requireSpaceRight(ClientSpace space) {
        if (space == ClientSpace.VIGIE) {
            teamsAccess.requireAccess();
        } else {
            atelierAccess.requireAccess();
        }
    }

    /** Postes de l'utilisateur, avec leur état de connexion. */
    @GetMapping
    public List<RunnerHostResponse> list() {
        atelierAccess.requireRunnerAccess();
        UUID userId = currentUser.requireId();
        return hostService.list(userId).stream()
                .map(host -> RunnerHostResponse.from(host,
                        statusService.statusOf(userId, host).connected()))
                .toList();
    }

    /**
     * <b>Vue d'ensemble</b> (F-49 / SF-49-01) : tous les postes, leur état, les projets rangés
     * dessous et l'activité observée sur chacun — en un seul appel.
     *
     * <p>Déclarée avant {@code /{hostId}} par lisibilité ; Spring privilégie de toute façon le
     * chemin littéral sur la variable, et un test d'intégration le vérifie.</p>
     */
    @GetMapping("/overview")
    public List<RunnerHostOverviewResponse> overview(
            @RequestParam(name = "space", required = false) String space) {
        atelierAccess.requireRunnerAccess();
        // F-106 / SF-106-01 : la vue d'un espace ne montre que les clients qui y sont activés.
        ClientSpace target = ClientSpace.parse(space);
        requireSpaceRight(target);
        UUID userId = currentUser.requireId();
        return spaceService.inSpace(userId, overviewService.overview(userId), target);
    }

    /**
     * <b>Sous-dossiers du poste</b> (F-71 / SF-71-02) : ce qu'on <b>clique</b> pour désigner le
     * dossier d'un projet, au lieu de le taper.
     *
     * <p>Un chemin tapé à la main crée un projet vide qui n'échoue qu'au <b>premier usage</b>, quand
     * plus personne ne fait le lien avec la faute de frappe. Décision du PO : le runner liste, on
     * clique.</p>
     *
     * <p>Le runner doit être <b>connecté</b> : sans machine, il n'y a rien à lister, et la gateway
     * le <b>dit</b> (409) plutôt que de rendre une liste vide qui ferait croire à une racine sans
     * sous-dossier.</p>
     *
     * <p>Déclaré avant {@code /{hostId}} par lisibilité, comme {@code /overview}.</p>
     *
     * @param path chemin relatif sous la racine ; absent ou vide = la racine elle-même
     */
    @GetMapping("/{hostId}/folders")
    public HostFoldersResponse folders(@PathVariable UUID hostId,
            @RequestParam(name = "path", required = false) String path) {
        atelierAccess.requireAccess();
        return folderBrowser.folders(currentUser.requireId(), hostId, path);
    }

    /**
     * <b>Ouvre un projet sur un dossier du poste</b> (F-72 / SF-72-01) — le second des deux gestes :
     * on a connecté une machine, on lui ajoute maintenant des projets, autant de fois qu'on veut et
     * <b>sans jamais réappairer</b>.
     *
     * <p>Un seul appel crée le projet <b>et</b> le rattache. Le parcours d'avant en demandait deux,
     * dans l'autre sens — créer un projet, puis lui trouver un poste — et un échec au second
     * laissait un projet sans machine, portant le nom du client : la seconde « entité EDENRED ».</p>
     *
     * <p><b>Aucun nom n'est demandé</b> : le projet prend celui de son dossier, et celui du poste
     * quand c'est la racine. Le nom n'est demandé <b>qu'une fois</b>, à la connexion du poste.</p>
     */
    @PostMapping("/{hostId}/projects")
    public ResponseEntity<WorkspaceDetailResponse> openProject(@PathVariable UUID hostId,
            @Valid @RequestBody(required = false) HostProjectRequest request) {
        atelierAccess.requireAccess();
        UUID userId = currentUser.requireId();
        RunnerHost host = hostService.requireOwned(userId, hostId);
        String path = request == null ? null : request.path();
        Workspace workspace = workspaceService.openOnHost(userId, hostId, path, host.getName());
        // Arborescence vide : le projet vit sur la MACHINE, et son contenu se lit par le runner
        // (SF-38-17). Aller le chercher ici obligerait à joindre le poste pour une création qui,
        // elle, n'en a pas besoin.
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(WorkspaceDetailResponse.from(workspace, List.of()));
    }

    /**
     * <b>Le terminal du poste</b> (F-74 / SF-74-01) : celui qui existe, ou celui qu'on crée.
     *
     * <p>Le trou de parcours qu'il bouche : le premier jour d'une mission, la racine du poste est
     * <b>vide</b> — pas de projet, donc pas de terminal, donc aucun moyen de cloner un dépôt depuis
     * le produit. Et au-delà du premier jour, beaucoup de gestes n'appartiennent à aucun projet :
     * {@code git}, un VPN, {@code terraform}, l'installation d'un outil.</p>
     *
     * <p><b>Un terminal comme les autres</b> : l'écran reçoit un {@code WorkspaceDetailResponse}
     * ordinaire et n'a plus qu'à ouvrir {@code /atelier/{id}}. Rien de nouveau à apprendre.</p>
     *
     * <p><b>{@code 200} et non {@code 201}</b> : l'appel est <b>idempotent</b> — il demande « le
     * terminal de ce poste » et le reçoit, qu'il ait fallu le créer ou non. Deux codes pour un seul
     * sens obligeraient chaque appelant à traiter une distinction dont il n'a que faire.</p>
     *
     * <p>Arborescence vide : le contenu vit sur la machine et se lit par le runner (SF-38-17). Le
     * runner n'a pas à être connecté pour <b>obtenir</b> le terminal — c'est une écriture en base ;
     * c'est l'exécution d'une commande qui exige une machine joignable, et elle a son refus.</p>
     */
    @PostMapping("/{hostId}/terminal")
    public WorkspaceDetailResponse openTerminal(@PathVariable UUID hostId) {
        atelierAccess.requireAccess();
        UUID userId = currentUser.requireId();
        // L'appartenance D'ABORD : un identifiant de poste venu du client ne suffit jamais à créer
        // quoi que ce soit dessous.
        hostService.requireOwned(userId, hostId);
        return WorkspaceDetailResponse.from(workspaceService.openHostTerminal(userId, hostId),
                List.of());
    }

    /**
     * <b>Le terminal Teams du poste</b> (F-89 / SF-89-01) : celui qui existe, ou celui qu'on crée.
     *
     * <p>C'est le point d'entrée du volet Teams, et il n'y en a pas d'autre : Teams n'est pas un
     * écran à boutons, c'est un terminal où l'on parle (cadrage §1). Le terminal est rattaché au
     * <b>poste</b> parce que c'est là que vit le navigateur observé (F-87).</p>
     *
     * <p><b>Deux gardes, dans cet ordre.</b> Le droit Teams d'abord — sans l'option, ce terminal
     * n'existe pas pour ce compte, et la réponse est un refus, pas un terminal vide. L'appartenance
     * du poste ensuite : un identifiant venu du client ne suffit jamais à créer quoi que ce soit
     * dessous.</p>
     *
     * <p><b>{@code 200} et non {@code 201}</b>, et arborescence vide : mêmes raisons qu'au terminal
     * du poste ci-dessus.</p>
     */
    @PostMapping("/{hostId}/teams-terminal")
    public WorkspaceDetailResponse openTeamsTerminal(@PathVariable UUID hostId) {
        atelierAccess.requireRunnerAccess();
        teamsAccess.requireAccess();
        UUID userId = currentUser.requireId();
        hostService.requireOwned(userId, hostId);
        // F-106 / SF-106-03 : le terminal Teams a déménagé dans la Vigie — il ne s'ouvre que pour un
        // client qui y est activé (409 sinon, rien n'est créé).
        spaceService.requireActive(userId, hostId, ClientSpace.VIGIE);
        return WorkspaceDetailResponse.from(workspaceService.openTeamsTerminal(userId, hostId),
                List.of());
    }

    /** Détail d'un poste possédé. */
    @GetMapping("/{hostId}")
    public RunnerHostResponse get(@PathVariable UUID hostId) {
        atelierAccess.requireRunnerAccess();
        UUID userId = currentUser.requireId();
        RunnerHost host = hostService.requireOwned(userId, hostId);
        return RunnerHostResponse.from(host, statusService.statusOf(userId, host).connected());
    }

    /**
     * <b>Journal de diagnostic</b> d'un poste possédé (F-132 / SF-132-02) : les derniers événements
     * de plomberie remontés par le runner (état du Chrome managé, sonde Teams, cycle de vie de la
     * capture, ticks de la Vigie, erreurs), du plus récent au plus ancien. Des <b>formes et des
     * états</b>, jamais un contenu.
     *
     * <p>Filtres facultatifs : {@code level} (niveau minimum), {@code since}/{@code until} (fenêtre
     * temporelle ISO-8601), {@code limit} (défaut 100, plafond 500). Isolation
     * {@code user_id}+{@code host_id} : un poste d'un autre utilisateur (ou inexistant) rend 404.</p>
     */
    @GetMapping("/{hostId}/diag")
    public List<fr.claudegateway.runner.dto.RunnerDiagResponse> diag(@PathVariable UUID hostId,
            @RequestParam(name = "level", required = false) String level,
            @RequestParam(name = "since", required = false) java.time.OffsetDateTime since,
            @RequestParam(name = "until", required = false) java.time.OffsetDateTime until,
            @RequestParam(name = "limit", required = false) Integer limit) {
        atelierAccess.requireRunnerAccess();
        UUID userId = currentUser.requireId();
        return diagService.list(userId, hostId,
                        fr.claudegateway.runner.diag.RunnerDiagLevel.parse(level), since, until, limit)
                .stream()
                .map(e -> fr.claudegateway.runner.dto.RunnerDiagResponse.from(e, objectMapper))
                .toList();
    }

    /**
     * <b>Passe un poste en DEBUG</b> le temps d'un diagnostic (F-132 / SF-132-05) : envoie au runner
     * une commande descendante ; le retour à {@code INFO} est <b>automatique</b> à l'expiration (aucune
     * commande de retour). Rend si la commande a été <b>remise</b> ({@code delivered=false} si le poste
     * n'est joignable — l'écran l'affiche, ce n'est pas une panne). Isolation {@code user_id}+{@code host_id}
     * (404 si le poste n'est pas possédé).
     */
    @PostMapping("/{hostId}/diag/level")
    public fr.claudegateway.runner.dto.RunnerDiagLevelResponse setDiagLevel(@PathVariable UUID hostId,
            @Valid @RequestBody(required = false) fr.claudegateway.runner.dto.RunnerDiagLevelRequest request) {
        atelierAccess.requireRunnerAccess();
        UUID userId = currentUser.requireId();
        Integer minutes = request == null ? null : request.minutes();
        return fr.claudegateway.runner.dto.RunnerDiagLevelResponse.from(
                diagControlService.enableDebug(userId, hostId, minutes));
    }

    /** Renomme un poste. */
    @PutMapping("/{hostId}")
    public RunnerHostResponse rename(@PathVariable UUID hostId,
            @Valid @RequestBody RunnerHostRequest request) {
        atelierAccess.requireRunnerAccess();
        UUID userId = currentUser.requireId();
        RunnerHost host = hostService.rename(userId, hostId, request.name());
        return RunnerHostResponse.from(host, statusService.statusOf(userId, host).connected());
    }

    /**
     * Déclare l'<b>état de mission</b> du poste (F-60 / SF-60-01) : où en est le travail chez ce
     * client — {@code ACTIVE}, {@code PENDING}, {@code CLOSED}.
     *
     * <p>Chemin dédié plutôt qu'un champ de plus sur le renommage : un corps de renommage qui
     * n'enverrait pas l'état remettrait la mission « en cours » sans que personne l'ait demandé.
     * Deux gestes, deux chemins, aucune perte silencieuse.</p>
     *
     * <p><b>Ce geste ne coupe rien</b> : aucun jeton révoqué, aucune liaison fermée, aucun projet
     * détaché, aucun journal effacé. Clôturer une mission range un poste, elle ne l'éteint pas —
     * le coupe-circuit reste {@code POST /{hostId}/kill}.</p>
     */
    @PutMapping("/{hostId}/mission")
    public RunnerHostResponse setMissionStatus(@PathVariable UUID hostId,
            @Valid @RequestBody HostMissionRequest request) {
        atelierAccess.requireRunnerAccess();
        UUID userId = currentUser.requireId();
        RunnerHost host = hostService.setMissionStatus(userId, hostId, request.missionStatus());
        return RunnerHostResponse.from(host, statusService.statusOf(userId, host).connected());
    }

    /**
     * Supprime un poste <b>vide</b> : coupe sa liaison, efface ses jetons et ses codes, puis la
     * ligne du poste.
     *
     * <p><b>Refusé tant qu'il reste des projets</b> (F-69 / SF-69-01), décision du PO : pas de
     * cascade. Le refus est <b>total</b> — il précède le coupe-circuit, donc aucun jeton n'est
     * révoqué, aucune liaison n'est coupée, aucun projet n'est touché. Un refus qui aurait déjà
     * débranché la machine ne serait pas un refus.</p>
     *
     * <p>Avant F-69, ce chemin <b>détachait</b> les projets : ils survivaient, sans machine, sans
     * que personne l'ait demandé. Ni cascade ni refus — une troisième voie, qu'on retire ici.</p>
     *
     * <p>La suppression de compte (SF-11-03) ne passe pas par là : elle efface les postes par le
     * repository, après avoir supprimé les projets. Cette garde ne la bloque donc pas.</p>
     */
    @DeleteMapping("/{hostId}")
    public ResponseEntity<Void> delete(@PathVariable UUID hostId) {
        atelierAccess.requireRunnerAccess();
        UUID userId = currentUser.requireId();
        RunnerHost host = hostService.requireOwned(userId, hostId);
        int remaining = workspaceService.listByHost(userId, hostId).size();
        if (remaining > 0) {
            throw new HostHasProjectsException(host.getName(), remaining);
        }
        // F-292 / SF-292-02 : la corbeille et les sujets fusionnés du poste partent avec lui (chemin F-69) — ils ne
        // bloquent pas la suppression (l'utilisateur ne les voit plus), mais aucune ligne ne survit à la machine.
        workspaceService.purgeArchivedOfHost(userId, hostId);
        // Le TERMINAL DU POSTE (F-74 / SF-74-01) part avec la machine, et n'a jamais bloqué ce
        // refus : ce n'est pas un projet, c'est le terminal de la machine qu'on supprime. Le
        // laisser vivre ferait une ligne orpheline qu'aucun écran ne montre — et le refus
        // ci-dessus, lui, deviendrait impossible à satisfaire si on l'y comptait.
        workspaceService.deleteHostTerminal(userId, hostId);
        // Et le TERMINAL TEAMS (F-89 / SF-89-01), pour la même raison exactement : sans sa machine,
        // il n'observe plus aucun navigateur. Son droit n'est PAS exigé ici — on supprime, et on ne
        // demande pas à quelqu'un qui a résilié l'option de la reprendre pour effacer ses traces.
        workspaceService.deleteTeamsTerminal(userId, hostId);
        // Et le SUJET DÉDIÉ AU RELEVÉ (F-247 / SF-247-18) : il n'inventorie plus rien sans sa machine.
        workspaceService.deleteJarvisReleve(userId, hostId);
        killSwitchService.kill(userId, hostId);
        hostService.deleteWithCredentials(userId, hostId);
        return ResponseEntity.noContent().build();
    }

    /** Génère le code d'appairage du poste — un seul suffit pour toute la machine. */
    @PostMapping("/{hostId}/pairing-code")
    public PairingCodeResponse createPairingCode(@PathVariable UUID hostId) {
        atelierAccess.requireRunnerAccess();
        UUID userId = currentUser.requireId();
        PairingCode code = pairingService.createPairingCode(userId, hostId);
        return new PairingCodeResponse(code.code(), code.expiresAt());
    }

    /** Jetons runner de ce poste (métadonnées seulement, jamais la valeur). */
    @GetMapping("/{hostId}/tokens")
    public List<RunnerTokenResponse> listTokens(@PathVariable UUID hostId) {
        atelierAccess.requireRunnerAccess();
        UUID userId = currentUser.requireId();
        return tokenService.list(userId, hostId).stream()
                .map(RunnerTokenResponse::from)
                .toList();
    }

    /** État « runner connecté / déconnecté » du poste. */
    @GetMapping("/{hostId}/status")
    public RunnerStatusResponse status(@PathVariable UUID hostId) {
        atelierAccess.requireRunnerAccess();
        UUID userId = currentUser.requireId();
        return RunnerStatusResponse.from(statusService.hostStatus(userId, hostId));
    }

    /**
     * Révoque un jeton runner <b>et coupe sa liaison sur-le-champ</b> (F-38 / SF-38-08) : sans cela,
     * la socket ouverte sous ce jeton continuait de servir les appels. Idempotent.
     */
    @DeleteMapping("/{hostId}/tokens/{tokenId}")
    public ResponseEntity<Void> revokeToken(@PathVariable UUID hostId, @PathVariable UUID tokenId) {
        atelierAccess.requireRunnerAccess();
        UUID userId = currentUser.requireId();
        killSwitchService.revokeToken(userId, hostId, tokenId);
        return ResponseEntity.noContent().build();
    }

    /**
     * <b>Coupe-circuit</b> (F-38 / SF-38-08) : révoque tous les jetons du poste, coupe la liaison en
     * cours et ramène <b>tous ses projets</b> à la cible {@code SANDBOX}. Idempotent — couper une
     * liaison déjà coupée n'est pas une erreur.
     */
    @PostMapping("/{hostId}/kill")
    public RunnerKillResponse kill(@PathVariable UUID hostId) {
        atelierAccess.requireRunnerAccess();
        UUID userId = currentUser.requireId();
        hostService.requireOwned(userId, hostId);
        return RunnerKillResponse.from(killSwitchService.kill(userId, hostId));
    }
}
