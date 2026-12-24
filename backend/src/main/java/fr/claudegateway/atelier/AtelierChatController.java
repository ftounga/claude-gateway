package fr.claudegateway.atelier;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import fr.claudegateway.ai.AIProviderException;
import fr.claudegateway.ai.AIProviderUnavailableException;
import fr.claudegateway.atelier.AtelierChatService.AtelierChatResult;
import fr.claudegateway.atelier.AtelierProgressListener.AtelierStepEvent;
import fr.claudegateway.atelier.AtelierProgressListener.AtelierConfirmRequest;
import fr.claudegateway.atelier.AtelierProgressListener.AtelierConfirmResolved;
import fr.claudegateway.atelier.AtelierProgressListener.AtelierQuestionRequest;
import fr.claudegateway.atelier.AtelierProgressListener.AtelierQuestionResolved;
import fr.claudegateway.atelier.dto.AgentAnswerRequest;
import fr.claudegateway.atelier.dto.AgentConfirmRequest;
import fr.claudegateway.atelier.dto.AtelierChatRequest;
import fr.claudegateway.atelier.dto.AtelierCompactResponse;
import fr.claudegateway.atelier.dto.AtelierChatResponse;
import fr.claudegateway.atelier.dto.AtelierChatResponse.AtelierAction;
import fr.claudegateway.atelier.dto.AtelierMessageResponse;
import fr.claudegateway.atelier.dto.AtelierResumeResponse;
import fr.claudegateway.atelier.dto.AtelierSteerResponse;
import fr.claudegateway.atelier.dto.AtelierTurnStateResponse;
import fr.claudegateway.atelier.dto.ThreadContextSummaryResponse;
import fr.claudegateway.atelier.dto.ThreadCostSummaryResponse;
import fr.claudegateway.atelier.dto.ThreadRecallResponse;
import fr.claudegateway.atelier.live.LiveTurn;
import fr.claudegateway.atelier.live.LiveTurnRegistry;
import fr.claudegateway.atelier.live.PendingApproval;
import fr.claudegateway.atelier.live.PendingQuestion;
import fr.claudegateway.atelier.live.RemoteTurnSource;
import fr.claudegateway.atelier.live.SseTurnSubscriber;
import fr.claudegateway.atelier.live.SteerReceipt;
import fr.claudegateway.atelier.live.TurnAsides;
import fr.claudegateway.atelier.live.TurnSteering;
import fr.claudegateway.atelier.live.TurnSubscriber;
import fr.claudegateway.atelier.live.WindowedTurnSubscriber;
import fr.claudegateway.auth.CurrentUser;
import fr.claudegateway.byok.ByokKeyRequiredException;
import fr.claudegateway.quota.QuotaExceededException;
import jakarta.validation.Valid;

/**
 * Endpoints de conversation de l'Atelier (F-28 / SF-28-02 + SF-28-05) : Claude lit/édite les fichiers
 * du workspace via une boucle tool-use. Identité issue du {@link CurrentUser} ; isolation
 * {@code user_id} appliquée dans le service (workspace d'un autre utilisateur => 404).
 */
@RestController
@RequestMapping("/workspaces/{id}/chat")
public class AtelierChatController {

    private static final Logger log = LoggerFactory.getLogger(AtelierChatController.class);

    /**
     * Durée de vie max d'un flux SSE (garde-fou ; un flux nominal se clôt bien avant).
     *
     * <p>Relevée de 300 000 à 900 000 ms en F-38 / SF-38-07 : avec l'outil {@code bash}, un tour peut
     * légitimement enchaîner plusieurs commandes de deux minutes. À 5 minutes, l'émetteur se fermait
     * <b>pendant</b> que la boucle continuait d'exécuter des commandes sur la machine de
     * l'utilisateur — écran figé, travail invisible. La borne qui fait foi est désormais le
     * <b>budget de tour</b> ({@link AtelierChatService#TURN_BUDGET_MS}, 600 000 ms) : la boucle rend
     * la main avant que ce garde-fou ne se déclenche.</p>
     */
    private static final long STREAM_TIMEOUT_MS = 900_000L;

    private final AtelierChatService atelierChatService;
    private final AtelierThreadService atelierThreadService;
    private final CurrentUser currentUser;
    private final AtelierAccessService atelierAccess;
    private final Executor chatStreamExecutor;
    private final Executor turnAttachExecutor;
    private final LiveTurnRegistry liveTurns;
    private final RemoteTurnSource remoteTurns;
    /** Décide si le coût d'un tour part à l'écran, et sous quelle forme (F-133 / SF-133-02). */
    private final fr.claudegateway.quota.TurnCostView turnCostView;
    /** L'économie du fil courant, servie à la commande vue {@code /cout} (F-165 / SF-165-02). */
    private final AtelierThreadCostService threadCostService;
    /** L'état mémoire du fil courant, servi à la commande vue {@code /contexte} (F-165 / SF-165-03). */
    private final AtelierThreadContextService threadContextService;
    /** Le rappel à la demande, servi à la commande action {@code /rappel} (F-165 / SF-165-06). */
    private final AtelierRecallService recallService;

    public AtelierChatController(AtelierChatService atelierChatService,
            AtelierThreadService atelierThreadService, CurrentUser currentUser,
            AtelierAccessService atelierAccess,
            @Qualifier("chatStreamExecutor") Executor chatStreamExecutor,
            @Qualifier("turnAttachExecutor") Executor turnAttachExecutor,
            LiveTurnRegistry liveTurns, RemoteTurnSource remoteTurns,
            fr.claudegateway.quota.TurnCostView turnCostView,
            AtelierThreadCostService threadCostService,
            AtelierThreadContextService threadContextService,
            AtelierRecallService recallService) {
        this.atelierChatService = atelierChatService;
        this.atelierThreadService = atelierThreadService;
        this.currentUser = currentUser;
        this.atelierAccess = atelierAccess;
        this.chatStreamExecutor = chatStreamExecutor;
        this.turnAttachExecutor = turnAttachExecutor;
        this.liveTurns = liveTurns;
        this.remoteTurns = remoteTurns;
        this.turnCostView = turnCostView;
        this.threadCostService = threadCostService;
        this.threadContextService = threadContextService;
        this.recallService = recallService;
    }

    @PostMapping
    public AtelierChatResponse chat(@PathVariable UUID id, @Valid @RequestBody AtelierChatRequest request) {
        atelierAccess.requireTerminalAccess(id);
        // F-232 / SF-232-06 (D8) : l'origine du message (compagnon verrouillé ou non), lue sur le thread de requête.
        atelierChatService.markPhoneLocked(currentUser.requireId(), id, request.chantier(), phoneLocked());
        atelierChatService.setLaneSplit(currentUser.requireId(), id, request.chantier(), request.splitOrDefault());
        if (request.viaJarvis()) {
            // F-241 / SF-241-03 (D17) : le mode présentation suit la marque « né à la voix ».
            atelierChatService.markPresentation(currentUser.requireId(), id, request.chantier(),
                    request.presentationOrDefault());
            // F-231 / SF-231-06 : le tour qui s'ouvre est né à la voix.
            atelierChatService.markVoiceTurn(currentUser.requireId(), id, request.chantier(),
                    request.heardBeforeCutOrNull());
        }
        // F-282 / SF-282-04 : la « suite » indiquée par l'utilisateur voyage avec le texte (marque retirée au service).
        // F-285 / SF-285-01 : la collecte Teams validée est consommée ICI (l'envoi) et sa carte voyage avec le texte.
        AtelierChatResult result = atelierChatService.chat(currentUser.requireId(), id, request.chantier(),
                withTeamsCard(currentUser.requireId(), id,
                        SubjectSelection.attach(
                                ComplementFollowUp.forTransport(request.message(), request.continuationOrDefault()),
                                request.subjectsOrNull()),
                        request.teamsCollectionId()),
                request.modeOrDefault(), request.forceOrDefault(),
                request.attachedDepositIdsOrEmpty());
        return new AtelierChatResponse(result.reply(), result.actions(), result.messageId(),
                result.inputTokens(), result.outputTokens(), result.activeSeconds(),
                result.budgetReached(), turnCostView.labelFor(result.costUsd(), null, turnCostView.callerIsAdmin()),
                result.planSubmitted());
    }

    /**
     * Chat d'atelier <b>en streaming</b> (SF-28-05) : relaie chaque étape (action fichier, commentaire
     * de tour) puis la réponse finale en SSE, sur un thread dédié. Les erreurs de pré-vol (quota,
     * isolation) sont émises <b>dans le flux</b> (événement {@code error} + {@code complete}), jamais
     * via l'{@code @ExceptionHandler} JSON global (qui produirait un 406 sur un endpoint SSE).
     */
    @PostMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@PathVariable UUID id, @Valid @RequestBody AtelierChatRequest request) {
        UUID userId = currentUser.requireId();
        // Le gating est résolu ICI (thread de requête) où le SecurityContext est disponible : le relais
        // s'exécute sur un thread du pool SSE qui n'hérite pas du contexte de sécurité. On capture un
        // booléen (jamais d'exception synchrone => pas de 406 sur cet endpoint SSE) et l'erreur d'accès
        // est émise DANS le flux ({@code error: forbidden}), comme les autres erreurs de pré-vol.
        boolean hasAccess = atelierAccess.hasTerminalAccess(id);
        // Le mode du tour (F-120 / SF-120-02) est résolu ICI, sur le thread de requête, comme le
        // gating : le relais tourne sur le pool SSE. Absent ⇒ ACT (comportement historique).
        fr.claudegateway.agent.AgentTurnMode mode = request.modeOrDefault();
        // Le COÛT du tour (F-133 / SF-133-02) suit la même règle, et pour la même raison : sa garde
        // d'administration lit le SecurityContext, absent du pool SSE. Évaluée là-bas, elle répond
        // « pas administrateur » et le montant disparaît du chemin NOMINAL de l'écran, sans la
        // moindre erreur pour le signaler (F-133 / SF-133-09).
        boolean admin = turnCostView.callerIsAdmin();
        // « Demander quand même » (F-161 / SF-161-01) est lu ICI pour la même raison que le mode :
        // le relais tourne sur le pool SSE. Une variable de thread posée sur le thread de requête y
        // serait invisible — et l'échappatoire de la porte du runner ne marcherait que sur le
        // chemin synchrone, celui que l'écran n'emprunte PAS.
        boolean force = request.forceOrDefault();
        // Les pièces jointes désignées (F-169 / SF-169-02) sont lues ICI, sur le thread de requête,
        // pour la même raison que le mode et `force` : le relais tourne sur le pool SSE.
        List<UUID> attachedDepositIds = request.attachedDepositIdsOrEmpty();
        // F-221 / SF-221-01 : le fil de l'envoi — null = fil commun du sujet.
        Integer chantier = request.chantier();
        // F-232 / SF-232-06 (D8) : le téléphone du compagnon était-il verrouillé ? Lu ICI (thread de requête, où vit le
        // SecurityContext) et posé sur le fil : le « oui » d'une action en attente n'exécutera rien sous cette marque.
        atelierChatService.markPhoneLocked(userId, id, chantier, phoneLocked());
        // F-221 / SF-221-05 : ce fil est-il montré dans un volet du split ? (ses suites s'y limitent)
        atelierChatService.setLaneSplit(userId, id, chantier, request.splitOrDefault());
        if (request.viaJarvis()) {
            // F-241 / SF-241-03 (D17) : le mode présentation suit la marque « né à la voix ».
            atelierChatService.markPresentation(userId, id, chantier, request.presentationOrDefault());
        }
        // F-282 / SF-282-04 : la « suite » indiquée par l'utilisateur voyage AVEC le texte — qu'il ouvre un tour, qu'il
        // devienne une précision (ici ou chez le pod pair) ou qu'il rouvre un tour de suite. Retirée au service.
        String transported = ComplementFollowUp.forTransport(request.message(), request.continuationOrDefault());
        // F-301 / SF-301-02 : les sujets cochés au lancement voyagent avec le texte (marque retirée au service).
        transported = SubjectSelection.attach(transported, request.subjectsOrNull());
        // F-285 / SF-285-01 : l'envoi consomme la collecte Teams validée ; sa carte voyage avec le texte (marque
        // retirée au service). Sans droit Forge, rien n'est consommé : le flux refusera l'envoi.
        String message = hasAccess ? withTeamsCard(userId, id, transported, request.teamsCollectionId()) : transported;
        SseEmitter emitter = newEmitter();
        fr.claudegateway.chat.SseStreamDispatch.submit(chatStreamExecutor, emitter,
                () -> relay(emitter, userId, id, chantier, message, mode, hasAccess, admin, force,
                        attachedDepositIds, request.viaJarvis(), request.heardBeforeCutOrNull()));
        return emitter;
    }


    /**
     * <b>Se rebrancher</b> sur le tour en cours de ce projet (F-84 / SF-84-02).
     *
     * <p>L'écran rouvre le terminal et rejoue ce qu'il a manqué depuis son <b>curseur</b>, puis
     * reprend le direct — ni doublon, ni trou. Chaque événement porte son numéro dans le champ
     * {@code id:} du protocole SSE : c'est ce numéro qu'un écran renvoie ici s'il se rebranche à
     * nouveau. {@code cursor=0} (le défaut) veut dire « je n'ai rien vu », et convient à un écran
     * neuf.</p>
     *
     * <p>Aucun tour vivant — ni ici, ni chez un pair joignable — et le flux dit {@code idle} puis se
     * clôt : c'est la <b>dégradation vers l'état d'origine</b>, celle de {@code RunnerCallRouter}.
     * Rien n'est deviné.</p>
     *
     * <p><b>Une vue rouverte n'est pas un flux de plus</b> : ce rebranchement passe par un exécuteur
     * distinct de celui des flux émetteurs, et ne prend aucune place au registre des terminaux
     * vivants (F-70) — la place appartient à l'onglet, qui n'a pas changé.</p>
     *
     * <p><b>Isolation</b> : le tour est cherché par le couple {@code (userId, workspaceId)}. Le tour
     * d'un autre utilisateur est <b>introuvable</b>, pas « refusé » : on ne se rebranche jamais sur
     * le tour d'autrui.</p>
     *
     * <p><b>Par fenêtres</b> (F-84 / SF-84-04) : avec {@code waitMs}, la réponse se <b>clôt</b> peu
     * après le premier événement de tour livré, ou à l'échéance. C'est ce qui fait passer le direct
     * au travers d'un proxy d'entreprise qui retient un flux SSE jusqu'à sa fin : une réponse close
     * est relâchée, et l'écran se rebranche avec son curseur. Sans {@code waitMs}, rien ne change.</p>
     */
    @GetMapping(path = "/attach", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter attach(@PathVariable UUID id,
            @RequestParam(name = "cursor", required = false) Long cursor,
            @RequestParam(name = "waitMs", required = false) Long waitMs,
            @RequestParam(name = "chantier", required = false) Integer chantier) {
        UUID userId = currentUser.requireId();
        // Gating résolu ICI, comme pour le flux d'émission : le pool n'hérite pas du SecurityContext,
        // et un refus doit partir DANS le flux (jamais un 406 sur un endpoint SSE).
        boolean hasAccess = atelierAccess.hasTerminalAccess(id);
        long from = cursor == null || cursor < 0 ? LiveTurn.FROM_START : cursor;
        SseEmitter emitter = newEmitter();
        fr.claudegateway.chat.SseStreamDispatch.submit(turnAttachExecutor, emitter,
                () -> attachRelay(emitter, userId, id, lane(chantier), from, waitMs, hasAccess));
        return emitter;
    }

    /** Le rebranchement historique, sans fenêtre (SF-84-02). */
    SseEmitter attach(UUID id, Long cursor) {
        return attach(id, cursor, null, null);
    }

    /** Le rebranchement par fenêtres, sur le fil commun (forme d'avant F-221). */
    SseEmitter attach(UUID id, Long cursor, Long waitMs) {
        return attach(id, cursor, waitMs, null);
    }

    /** L'état du tour du fil commun (forme d'avant F-221). */
    AtelierTurnStateResponse turnState(UUID id) {
        return turnState(id, null);
    }

    /** La précision au fil désigné par le corps, sinon au fil commun (forme d'avant F-221). */
    AtelierSteerResponse steer(UUID id, AtelierChatRequest request) {
        return steer(id, request, null);
    }

    /** Le fil demandé (F-221 / SF-221-01) : un numéro ≥ 1, sinon le fil commun. */
    private static Integer lane(Integer chantier) {
        return chantier != null && chantier >= 1 ? chantier : null;
    }

    /**
     * L'état du tour de ce projet (F-84 / SF-84-02) : vivant ou non, et à quel curseur il en est.
     *
     * <p>Endpoint JSON classique. Un tour qui tourne sur un <b>autre pod</b> est rendu comme vivant :
     * la question posée est « est-ce que ça tourne ? », et l'endroit où cela tourne n'est pas une
     * affaire d'écran.</p>
     */
    @GetMapping("/turn")
    public AtelierTurnStateResponse turnState(@PathVariable UUID id,
            @RequestParam(name = "chantier", required = false) Integer chantier) {
        atelierAccess.requireTerminalAccess(id);
        UUID userId = currentUser.requireId();
        Integer fil = lane(chantier);
        if (fil != null) {
            // Isolation d'abord (F-221 / SF-221-01) : le fil d'un chantier se demande sur SON sujet — un
            // sujet d'autrui rend 404 avant toute recherche de tour.
            atelierChatService.requireSteerable(userId, id);
        }
        Optional<LiveTurn> local = liveTurns.find(userId, id, fil);
        if (local.isPresent()) {
            LiveTurn turn = local.get();
            return new AtelierTurnStateResponse(true, turn.turnId(), turn.cursor(),
                    turn.startedAtMs(),
                    turn.pendingApproval().map(AtelierTurnStateResponse.PendingApprovalView::of)
                            .orElse(null),
                    // F-226 / SF-226-04 : la question en attente, lisible sans le flux (volet rouvert).
                    turn.pendingQuestion().map(AtelierTurnStateResponse.PendingQuestionView::of)
                            .orElse(null));
        }
        return remoteTurns.findRemoteTurn(userId, id, fil)
                .map(state -> new AtelierTurnStateResponse(true, state.turnId(), state.cursor(),
                        state.startedAtMs(),
                        AtelierTurnStateResponse.PendingApprovalView.of(state.pending())))
                .orElseGet(AtelierTurnStateResponse::idle);
    }

    /**
     * Branche ce spectateur sur le tour : d'abord ici, sinon chez un pair, sinon {@code idle}.
     *
     * <p>Dans le cas <b>local</b>, cette méthode rend la main alors que le flux reste ouvert : le
     * spectateur est inscrit au tour, et c'est la fin du tour qui clôra son flux. Dans le cas
     * <b>relayé</b>, elle tient le thread pendant la lecture du pair — d'où l'exécuteur dédié.</p>
     */
    private void attachRelay(SseEmitter emitter, UUID userId, UUID workspaceId, Integer chantier, long cursor,
            Long waitMs, boolean hasAccess) {
        SseTurnSubscriber sse = new SseTurnSubscriber(emitter);
        TurnSubscriber subscriber = sse;
        if (!hasAccess) {
            subscriber.deliver(TurnAsides.error("forbidden"));
            subscriber.finish();
            return;
        }
        Optional<LiveTurn> local = liveTurns.find(userId, workspaceId, chantier);
        if (local.isPresent()) {
            LiveTurn turn = local.get();
            if (waitMs != null) {
                subscriber = WindowedTurnSubscriber.open(sse, turn, windowTimer(), waitMs);
            }
            if (!subscriber.deliver(TurnAsides.attached(turn.turnId(), turn.cursor(),
                    turn.startedAtMs()))) {
                return;
            }
            if (!turn.attach(subscriber, cursor)) {
                // Le tour s'est terminé entre la recherche et le branchement, ou le spectateur est
                // parti pendant le rejeu : dans les deux cas, il n'y a plus rien à suivre.
                subscriber.finish();
            }
            return;
        }
        Optional<RemoteTurnSource.RemoteTurnState> remote =
                remoteTurns.findRemoteTurn(userId, workspaceId, chantier);
        if (remote.isEmpty()) {
            subscriber.deliver(TurnAsides.idle());
            subscriber.finish();
            return;
        }
        if (waitMs != null) {
            // Même fenêtre pour un tour relayé depuis un pair : la réponse se clôt à l'échéance ou
            // après le premier événement, et le relais s'arrête au prochain envoi refusé.
            subscriber = WindowedTurnSubscriber.open(sse, null, windowTimer(), waitMs);
        }
        if (!subscriber.deliver(TurnAsides.attached(remote.get().turnId(), remote.get().cursor(),
                remote.get().startedAtMs()))) {
            return;
        }
        // Le pair peut avoir terminé son tour entre la sonde et le flux : le relais rend alors
        // `false`, et le flux se clôt sans rien inventer.
        remoteTurns.streamRemoteTurn(userId, workspaceId, chantier, cursor, subscriber);
        subscriber.finish();
    }

    /**
     * Dépose une <b>précision</b> pour le tour en cours (F-39 / SF-39-19) : elle sera lue au début
     * de l'étape suivante, et l'agent en tiendra compte sans que rien s'arrête.
     *
     * <p>À ne pas confondre avec l'interruption, juste en dessous : celle-ci arrête le tour, celle-là
     * l'enrichit. C'est le geste le plus fréquent — préciser sans casser.</p>
     *
     * <p><b>F-84 / SF-84-06</b> : la précision entre dans le <b>tour vivant</b>, ici ou chez le pair
     * qui l'exécute, et rend son identifiant. Plus aucun tour ⇒ {@code 409 no_live_turn} : l'écran
     * l'envoie alors comme un message.</p>
     *
     * <p><b>F-121 / SF-121-11</b> : le refus {@code 409 too_many_steers} ne vient plus du
     * <b>nombre</b> de précisions (au-delà de dix, elles se fondent dans la dernière) mais du
     * <b>volume</b> de texte en attente.</p>
     */
    @PostMapping("/steer")
    public AtelierSteerResponse steer(@PathVariable UUID id,
            @Valid @RequestBody AtelierChatRequest request,
            @RequestParam(name = "chantier", required = false) Integer chantier) {
        atelierAccess.requireTerminalAccess(id);
        UUID userId = currentUser.requireId();
        // Isolation d'abord : un projet d'autrui rend 404, avant de chercher le moindre tour.
        atelierChatService.requireSteerable(userId, id);
        // F-221 / SF-221-01 : le fil de la précision — le corps ou le paramètre, le corps d'abord.
        Integer fil = lane(request.chantier() != null ? request.chantier() : chantier);
        SteerReceipt receipt = new TurnSteering(liveTurns, remoteTurns)
                // F-282 / SF-282-04 : une précision marquée « suite » porte la marque (lue puis retirée au service).
                .steer(userId, id, fil, withTeamsCard(userId, id,
                        ComplementFollowUp.forTransport(request.message().trim(), request.continuationOrDefault()),
                        request.teamsCollectionId()))
                .orElseThrow(() -> new NoLiveTurnException(
                        "Le tour vient de se terminer : envoyez ce message comme une nouvelle demande."));
        if (!receipt.accepted()) {
            throw new TooManySteersException(
                    "Trop de texte en attente pour ce message ; laissez-le avancer.");
        }
        return new AtelierSteerResponse(receipt.steerId(), receipt.turnId());
    }

    /**
     * Interrompt le tour d'atelier en cours sur ce projet (F-38 / SF-38-07, même geste que F-32
     * SF-32-02). La commande éventuellement lancée sur la machine de l'utilisateur est <b>tuée</b>,
     * et la boucle s'arrête à la frontière sûre suivante.
     *
     * <p>Volontairement <b>idempotent</b> : interrompre alors que rien ne tourne n'est pas une
     * erreur (la marque est effacée à l'ouverture du prochain tour). L'isolation {@code user_id} est
     * appliquée par le service ({@code requireOwned} d'abord : 404 sur un projet d'autrui).</p>
     */
    @PostMapping("/interrupt")
    public ResponseEntity<Void> interrupt(@PathVariable UUID id,
            @RequestParam(name = "chantier", required = false) Integer chantier) {
        atelierAccess.requireTerminalAccess(id);
        atelierChatService.interruptChat(currentUser.requireId(), id, lane(chantier));
        return ResponseEntity.noContent().build();
    }

    /**
     * Tranche une demande d'autorisation posée par le tour en cours (F-38 / SF-38-08, décision D7) :
     * autorise la commande, ou la refuse avec un motif que le modèle recevra.
     *
     * <p>Endpoint JSON classique (pas SSE) : le tour attend sur son flux, cette réponse arrive sur
     * une autre requête. Sans réponse dans le délai imparti, la commande est <b>refusée</b> — le
     * silence ne vaut pas autorisation. L'isolation {@code user_id} est appliquée par le service
     * ({@code requireOwned} d'abord : 404 sur un projet d'autrui), et une demande qui n'attend plus
     * rien renvoie 409 plutôt que de laisser croire à une autorisation passée.</p>
     */
    @PostMapping("/confirm")
    public ResponseEntity<?> confirm(@PathVariable UUID id,
            @Valid @RequestBody AgentConfirmRequest request,
            @RequestParam(name = "chantier", required = false) Integer chantier) {
        atelierAccess.requireTerminalAccess(id);
        // F-232 / SF-232-06 (D8) : téléphone verrouillé, aucune autorisation d'outil ne part (le refus, lui, passe).
        if (request.allows() && phoneLocked()) {
            return ResponseEntity.status(HttpStatus.LOCKED).body(new fr.claudegateway.shared.error.ErrorResponse(
                    "jarvis_phone_locked", "Déverrouillez le téléphone pour autoriser cette action."));
        }
        atelierChatService.confirmToolUse(currentUser.requireId(), id, lane(chantier), request.toolUseId(),
                request.allows(), request.reason(), request.allowsAll(), request.alwaysAllowsCommand());
        return ResponseEntity.noContent().build();
    }

    /** F-232 / SF-232-06 — la requête vient-elle de la session d'un compagnon dont le téléphone était verrouillé ? */
    private boolean phoneLocked() {
        return currentUser.companionSession().map(fr.claudegateway.auth.CompanionSession::locked).orElse(false);
    }

    /**
     * Répond à une <b>question structurée</b> posée par le tour en cours (F-164 / SF-164-01) : les
     * choix (et l'éventuelle réponse libre) sont rendus au modèle, qui reprend le tour.
     *
     * <p>Endpoint JSON classique (pas SSE), <b>répondable depuis n'importe quel appareil</b> : le tour
     * attend sur son flux, cette réponse arrive sur une autre requête, peut-être un autre appareil, et
     * le service la diffuse au pod qui exécute si besoin. L'isolation {@code user_id} est appliquée par
     * le service ({@code requireOwned} d'abord : 404 sur un projet d'autrui). <b>Robuste</b> : une
     * réponse en double ou tardive ne trouve rien en attente et renvoie 409, sans rien casser.</p>
     */
    @PostMapping("/answer")
    public ResponseEntity<Void> answer(@PathVariable UUID id,
            @Valid @RequestBody AgentAnswerRequest request) {
        atelierAccess.requireTerminalAccess(id);
        atelierChatService.answerQuestion(currentUser.requireId(), id, request.callId(),
                request.toEntries());
        return ResponseEntity.noContent().build();
    }

    /**
     * État de reprise du fil (F-39 / SF-39-04, décision D5) : ce que le prochain tour rejouera, et
     * s'il faut poser la question. Par défaut le fil reprend en silence — l'écran n'appelle cette
     * route que pour savoir s'il doit, exceptionnellement, proposer un choix.
     *
     * <p>Isolation {@code user_id} appliquée par le service ({@code requireOwned} : 404 sur un
     * projet d'autrui).</p>
     */
    @GetMapping("/resume")
    public AtelierResumeResponse resume(@PathVariable UUID id) {
        atelierAccess.requireTerminalAccess(id);
        return atelierThreadService.resumeState(currentUser.requireId(), id);
    }

    /**
     * <b>L'économie du fil courant</b> (F-165 / SF-165-02) : la matière de la commande vue {@code /cout}.
     *
     * <p><b>Une vue, aucun tour.</b> C'est une <b>lecture</b> : coût cumulé et du dernier tour,
     * décomposition écriture / lecture / sortie, part de cache chaud, taille du contexte vivant, part
     * rangée vs vivante, mini-tendance — <b>sans</b> jamais passer par la boucle modèle. « Vérifier son
     * coût ne doit rien coûter » (cadrage F-165).</p>
     *
     * <p><b>Isolation</b> : l'identité vient du {@link CurrentUser} (JWT) ; le service applique
     * {@code requireOwned} (404 indiscernable sur un projet d'autrui) et filtre {@code user_id} +
     * {@code workspace_id} sur le journal — un utilisateur ne voit <b>que</b> son propre fil, jamais le
     * coût d'un autre.</p>
     */
    @GetMapping("/cost-summary")
    public ThreadCostSummaryResponse costSummary(@PathVariable UUID id) {
        atelierAccess.requireTerminalAccess(id);
        return threadCostService.summary(currentUser.requireId(), id);
    }

    /**
     * <b>L'état mémoire du fil courant</b> (F-165 / SF-165-03) : la matière de la commande vue
     * {@code /contexte}.
     *
     * <p><b>Une vue, aucun tour.</b> C'est une <b>lecture</b> qui compose l'état de reprise, la taille du
     * contexte vivant, la progression vers le seuil de compaction, la présence d'un résumé ancré et
     * l'état du rappel — <b>sans</b> jamais passer par la boucle modèle ni rien recalculer côté modèle.
     * « Vérifier son coût ne doit rien coûter » (cadrage F-165) vaut aussi pour vérifier sa mémoire.</p>
     *
     * <p><b>Isolation</b> : l'identité vient du {@link CurrentUser} (JWT) ; le service applique
     * {@code requireOwned} (404 indiscernable sur un projet d'autrui) et filtre {@code user_id} sur le
     * journal et le workspace — un utilisateur ne voit <b>que</b> son propre fil.</p>
     */
    @GetMapping("/context-summary")
    public ThreadContextSummaryResponse contextSummary(@PathVariable UUID id) {
        atelierAccess.requireTerminalAccess(id);
        return threadContextService.summary(currentUser.requireId(), id);
    }

    /**
     * <b>Rappel à la demande</b> (F-165 / SF-165-06) : la matière de la commande action {@code /rappel}.
     *
     * <p><b>Une recherche, aucun tour.</b> C'est une <b>lecture</b> qui réutilise la recherche du recall
     * F-162 (sémantique puis mot-clé) pour surfacer des extraits de l'historique du fil — <b>sans</b>
     * jamais passer par la boucle modèle. « Vérifier son coût ne doit rien coûter » vaut aussi pour
     * retrouver un détail.</p>
     *
     * <p><b>Isolation</b> : identité du {@link CurrentUser} (JWT) ; le service applique {@code requireOwned}
     * (404 indiscernable sur un fil d'autrui) et filtre {@code user_id} + {@code workspace_id} sur la
     * recherche — jamais l'historique d'un autre.</p>
     */
    @GetMapping("/recall")
    public ThreadRecallResponse recall(@PathVariable UUID id, @RequestParam("q") String q) {
        atelierAccess.requireTerminalAccess(id);
        return recallService.search(currentUser.requireId(), id, q);
    }

    /**
     * Nouveau départ (F-39 / SF-39-04, décision D1) : les tours passés cessent d'être rejoués.
     *
     * <p><b>Rien n'est supprimé</b> — {@code GET /workspaces/{id}/chat} continue de renvoyer toute
     * la conversation. Seule la mémoire que l'agent en a repart de zéro, ce qui rend le geste
     * réversible : l'utilisateur peut toujours relire, et rien ne l'empêche de reparler du même
     * sujet.</p>
     */
    @PostMapping("/restart")
    public AtelierResumeResponse restart(@PathVariable UUID id) {
        atelierAccess.requireTerminalAccess(id);
        return atelierThreadService.restart(currentUser.requireId(), id);
    }

    /**
     * <b>Compacter maintenant</b> (F-162 / SF-162-04) : la compaction <b>douce</b> à la demande.
     *
     * <p>À ne pas confondre avec le « Nouveau départ » ({@link #restart}) juste au-dessus : celui-là est
     * un reset <b>dur</b> (le résumé est effacé, l'historique replié) ; celui-ci <b>conserve le résumé</b>
     * — il résume les vieux tours pour alléger le contexte vif tout en gardant la mémoire. Deux gestes,
     * deux chemins.</p>
     *
     * <p>Retourne le nombre de tours résumés ({@code summarizedTurns}) : l'écran s'en sert pour le
     * marqueur « Conversation compactée · N tours résumés » (rendu SF-162-03), ou pour dire « Rien à
     * compacter » quand N vaut 0. Best-effort : un échec de synthèse n'est pas une erreur (fil intact).</p>
     *
     * <p><b>Isolation {@code user_id}</b> appliquée par le service ({@code requireOwned} : 404 sur un
     * projet d'autrui — un utilisateur ne compacte que SON workspace).</p>
     */
    @PostMapping("/compact")
    public AtelierCompactResponse compact(@PathVariable UUID id) {
        atelierAccess.requireTerminalAccess(id);
        AtelierChatService.AtelierCompactResult result =
                atelierChatService.compactManually(currentUser.requireId(), id);
        return new AtelierCompactResponse(result.compacted(), result.summarizedTurns());
    }

    @GetMapping
    public List<AtelierMessageResponse> history(@PathVariable UUID id,
            @RequestParam(name = "chantier", required = false) Integer chantier) {
        atelierAccess.requireTerminalAccess(id);
        UUID userId = currentUser.requireId();
        // F-221 / SF-221-01 : sans `chantier`, tout le sujet (inchangé) ; avec, ce que voit le fil.
        List<fr.claudegateway.atelier.AtelierMessage> messages =
                atelierChatService.history(userId, id, lane(chantier));
        // F-169 / SF-169-02 : les pièces jointes de chaque message, chargées en UN lot (pas de N+1),
        // isolation (user_id, workspace_id) au service. Un message sans pièce jointe rend `files` vide.
        java.util.Map<UUID, List<fr.claudegateway.atelier.deposit.AtelierAttachedFile>> filesByMessage =
                atelierChatService.attachedFilesByMessage(userId, id,
                        messages.stream().map(fr.claudegateway.atelier.AtelierMessage::getId).toList());
        // F-285 / SF-285-01 : les cartes Teams des messages qui en portent une, en UN lot, filtrées (user_id, sujet).
        java.util.Map<UUID, fr.claudegateway.teamsuia.TeamsUiaCard> cards = teamsCollect == null ? java.util.Map.of()
                : teamsCollect.cards(userId, id, messages.stream()
                        .map(fr.claudegateway.atelier.AtelierMessage::getTeamsCollectionId)
                        .filter(java.util.Objects::nonNull).distinct().toList());
        return messages.stream()
                .map(message -> AtelierMessageResponse.from(message, turnCostView,
                        filesByMessage.get(message.getId()))
                        .withTeams(message.getTeamsCollectionId() == null ? null
                                : cards.get(message.getTeamsCollectionId())))
                .toList();
    }

    /** Les collectes Teams (F-285 / SF-285-01) ; absent dans les tests qui construisent le contrôleur à la main. */
    private fr.claudegateway.teamsuia.TeamsUiaCollectService teamsCollect;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setTeamsCollectService(fr.claudegateway.teamsuia.TeamsUiaCollectService teamsCollect) {
        this.teamsCollect = teamsCollect;
    }

    /**
     * F-285 / SF-285-01 — <b>l'envoi consomme</b> la collecte Teams validée (aperçu du composer ou carte en attente) et
     * pose sa marque dans le texte transporté ; une collecte d'autrui, d'un autre sujet, annulée ou inconnue est
     * ignorée : le message part, sans carte. Best-effort : un échec ne bloque jamais l'envoi.
     */
    private String withTeamsCard(UUID userId, UUID workspaceId, String text, UUID collectionId) {
        if (collectionId == null || teamsCollect == null) {
            return text;
        }
        try {
            if (teamsCollect.commit(userId, workspaceId, collectionId)) {
                return TeamsCardRef.attach(text, collectionId);
            }
        } catch (RuntimeException ex) {
            log.warn("Collecte Teams non consommée (sujet={}) : {}", workspaceId, ex.getMessage());
        }
        return text;
    }

    /**
     * L'émetteur du flux. Isolé en une méthode pour qu'un test puisse fournir celui d'un
     * <b>navigateur parti</b> — l'objet même que F-84 devait cesser de confondre avec un ordre
     * d'arrêt. Jamais redéfini en production.
     */
    SseEmitter newEmitter() {
        return new SseEmitter(STREAM_TIMEOUT_MS);
    }

    /** Le minuteur des fenêtres (SF-84-04). Isolé pour qu'un test l'avance à la main. */
    WindowedTurnSubscriber.Timer windowTimer() {
        return WindowedTurnSubscriber.sharedTimer();
    }

    /**
     * Exécute la boucle tool-use en <b>publiant</b> chaque étape dans le tour vivant, et traduit
     * toute erreur en événement {@code error}.
     *
     * <p><b>F-84 / SF-84-01</b> : l'émetteur n'est plus le destinataire des étapes, il est
     * <b>abonné</b> au tour. Un envoi qui échoue détache ce seul spectateur ; le tour, lui, continue.
     * Il ne s'arrête plus que parce qu'il a fini, parce qu'il a atteint son plafond, ou parce que
     * l'utilisateur l'a <b>interrompu</b> explicitement (F-32 / SF-38-07) — jamais parce qu'un
     * navigateur est parti.</p>
     */
    /**
     * Le montant du tour, suivi de sa <b>part de contexte relue</b> (F-134 / SF-134-03) :
     * {@code "0,42 € · 91 % relu"}.
     *
     * <p>Relire coûte un vingtième d'écrire : cette part est donc le seul chiffre qui dise, d'un
     * coup d'œil, si le cache fait son travail — et une régression future s'y verra sans qu'on ait
     * à interroger la base.</p>
     */
    private String labelOf(AtelierChatResult result, boolean admin) {
        String amount = turnCostView.labelFor(result.costUsd(), admin);
        if (amount == null || result.reusedPercent() == null) {
            return amount;
        }
        return amount + " · " + result.reusedPercent() + " % relu";
    }

    private void relay(SseEmitter emitter, UUID userId, UUID workspaceId, Integer chantier, String message,
            fr.claudegateway.agent.AgentTurnMode mode, boolean hasAccess, boolean admin,
            boolean force, List<UUID> attachedDepositIds, boolean viaJarvis, String heardBeforeCut) {
        LiveTurn turn;
        if (hasAccess) {
            // UN ENVOI PENDANT UN TOUR EST UNE PRÉCISION (F-84 / SF-84-06, décision du PO du
            // 2026-09-13). Avant, il REMPLAÇAIT le tour vivant : l'ancienne boucle continuait à
            // l'aveugle, et deux boucles ont tourné en parallèle sur le même projet — l'écran revenu
            // n'avait pas vu le tour, son rebranchement étant retenu par un proxy (SF-84-04).
            String text = message == null ? "" : message.trim();
            // F-221 / SF-221-01 : la précision et le tour neuf sont cherchés dans le FIL de l'envoi —
            // un envoi au chantier 8 ne tombe jamais dans la course du chantier 7.
            if (liveTurns.find(userId, workspaceId, chantier).isEmpty()
                    && steerRemoteTurn(emitter, userId, workspaceId, chantier, text)) {
                return;
            }
            LiveTurnRegistry.Entry entry = liveTurns.openOrSteer(userId, workspaceId, chantier, text);
            if (entry.receipt() != null) {
                followSteeredTurn(emitter, entry);
                return;
            }
            turn = entry.turn();
        } else {
            turn = liveTurns.open(userId, workspaceId, chantier);
        }
        turn.attach(new SseTurnSubscriber(emitter), LiveTurn.FROM_START);
        String outcome = "echec_fatal";
        try {
            if (!hasAccess) {
                throw new AtelierAccessDeniedException();
            }
            // La demande est prise en main (F-84 / SF-84-04) : premier événement du tour, AVANT tout
            // appel fournisseur — le premier aller-retour peut durer des dizaines de secondes sur un
            // long contexte. Il sert aussi de SONDE à l'écran : sur un réseau direct il arrive en
            // quelques millisecondes ; s'il n'arrive pas, c'est qu'un proxy retient le flux, et
            // l'écran passe au suivi par fenêtres.
            turn.publish("started", new StreamStarted(turn.turnId().toString(), turn.startedAtMs()));
            AtelierProgressListener listener = new AtelierProgressListener() {
                @Override
                public void onAction(AtelierStepEvent step) {
                    turn.publish("action", step);
                }

                @Override
                public void onText(String text) {
                    turn.publish("text", new StreamText(text));
                }

                @Override
                public void onOutput(String chunk) {
                    turn.publish("output", new StreamOutput(chunk));
                }

                @Override
                public void onProgress(long tokens) {
                    turn.publish("progress", new StreamProgress(tokens));
                }

                /**
                 * La COMPACTION démarre (F-162 / SF-162-03) : l'écran montre une barre indéterminée
                 * « Compaction de la conversation… ». Émis seulement quand une compaction a bien lieu.
                 */
                @Override
                public void onCompactionStarted() {
                    turn.publish("compaction", new StreamCompaction(true, 0));
                }

                /**
                 * La COMPACTION est terminée (F-162 / SF-162-03) : la barre disparaît et, si des tours
                 * ont été résumés, un marqueur « Conversation compactée · N tours résumés » reste dans le
                 * flux. {@code summarizedTurns == 0} ⇒ barre retirée sans marqueur.
                 */
                @Override
                public void onCompactionDone(int summarizedTurns) {
                    turn.publish("compaction", new StreamCompaction(false, summarizedTurns));
                }

                /** Le RECALL a retrouvé un détail (F-162 / SF-162-03) : « Détail rappelé · tour N ». */
                @Override
                public void onRecalled(String repere) {
                    turn.publish("recall", new StreamRecall(repere));
                }

                @Override
                public void onPlan(fr.claudegateway.atelier.AtelierPlan plan) {
                    turn.publish("plan", streamPlan(plan));
                }

                /**
                 * Un BLOC RICHE posé dans le fil (F-89 / SF-89-02) : carte, moments, liste. Relayé
                 * au fil de l'eau, comme le plan — un compte rendu qui n'apparaîtrait qu'à la fin
                 * du tour laisserait l'écran muet pendant qu'un agent lit trente fils.
                 *
                 * <p>Le bloc est déjà VALIDÉ : l'écran n'a rien à filtrer, et c'est exactement ce
                 * qu'on veut — un écran qui écarterait les lignes sans source afficherait un compte
                 * rendu amputé sans le dire.</p>
                 */
                @Override
                public void onCard(String toolUseId,
                        fr.claudegateway.teams.block.TeamsBlockCard card) {
                    turn.publish("card", new StreamCard(toolUseId, card));
                }

                /**
                 * Un COURRIEL mis en file (F-110 / SF-110-02) : le bloc « Courriel envoyé », relayé au fil de
                 * l'eau dans tout terminal. Le reçu ne porte jamais le corps.
                 */
                @Override
                public void onEmail(String toolUseId, fr.claudegateway.mail.ClientMailReceipt receipt) {
                    turn.publish("email", new StreamEmail(toolUseId, receipt));
                }

                /** La page publiée (F-109 / SF-109-03) : le bloc « Page publiée », au fil de l'eau. */
                @Override
                public void onPage(String toolUseId, fr.claudegateway.pages.PageBlock page) {
                    turn.publish("page", new StreamPage(toolUseId, page));
                }

                /** Les captures de preuve (F-212 / SF-212-03), au fil de l'eau. */
                @Override
                public void onProof(String toolUseId, fr.claudegateway.atelier.proof.ProofBlock proof) {
                    turn.publish("proof", new StreamProof(toolUseId, proof));
                }

                /** La galerie d'images (F-278 / SF-278-01), au fil de l'eau. */
                @Override
                public void onGallery(String toolUseId, fr.claudegateway.atelier.gallery.GalleryBlock gallery) {
                    turn.publish("gallery", new StreamGallery(toolUseId, gallery));
                }

                /** La vidéo publiée (F-213 / SF-213-01), au fil de l'eau. */
                @Override
                public void onVideo(String toolUseId, fr.claudegateway.videos.VideoBlock video) {
                    turn.publish("video", new StreamVideo(toolUseId, video));
                }

                /** Les sons publiés (F-213 / SF-213-01), au fil de l'eau. */
                @Override
                public void onAudio(String toolUseId, fr.claudegateway.videos.AudioBlock audio) {
                    turn.publish("audio", new StreamAudio(toolUseId, audio));
                }

                /** La carte d'une attente (F-175 / SF-175-05), au fil de l'eau. */
                @Override
                public void onAttente(String toolUseId, fr.claudegateway.atelier.actions.AttenteBlock attente) {
                    turn.publish("attente", new StreamAttente(toolUseId, attente));
                }

                /** Le bloc de passation vers un sujet (F-179 / SF-179-01), au fil de l'eau. */
                @Override
                public void onHandoff(String toolUseId, SubjectHandoff handoff) {
                    turn.publish("handoff", new StreamHandoff(toolUseId, handoff));
                }

                /** La carte de proposition de gouvernance (F-177 / SF-177-02), au fil de l'eau. */
                @Override
                public void onGovernanceProposal(String toolUseId,
                        fr.claudegateway.atelier.proposal.GovernanceProposalBlock proposal) {
                    turn.publish("proposal", new StreamProposal(toolUseId, proposal));
                }

                /**
                 * Le parcours du sujet a changé (F-208 / SF-208-02) : l'écran relit le tableau des chantiers
                 * pendant le tour. Aucun contenu dans l'événement.
                 */
                @Override
                public void onJourney(String tool, Integer chantier) {
                    turn.publish("journey", new StreamJourney(tool, chantier));
                }

                /** La carte « Enregistrer ce besoin ? » (F-205 / SF-205-01), au fil de l'eau. */
                @Override
                public void onAppRequest(String toolUseId,
                        fr.claudegateway.atelier.besoin.AppRequestBlock besoin) {
                    turn.publish("besoin", new StreamAppRequest(toolUseId, besoin));
                }

                /** Les questions du tour (F-210 / SF-210-01) : l'instantané complet, au fil de l'eau. */
                @Override
                public void onQuestions(fr.claudegateway.atelier.questions.TurnQuestions.Snapshot snapshot) {
                    if (snapshot != null) {
                        turn.publish("questions", snapshot);
                    }
                }

                /**
                 * Une demande d'autorisation n'est plus seulement relayée : elle devient l'ÉTAT du
                 * tour (F-84 / SF-84-03). Un écran qui arrive après coup la trouve encore en
                 * attente, au lieu de l'avoir manquée avec le flux qui la portait.
                 */
                @Override
                public void onConfirmRequest(AtelierConfirmRequest request) {
                    turn.publishApprovalRequest(request, new PendingApproval(request.toolUseId(),
                            request.tool(), request.detail(), request.timeoutMs(),
                            System.currentTimeMillis()));
                }

                @Override
                public void onConfirmResolved(AtelierConfirmResolved resolved) {
                    turn.publishApprovalResolved(resolved, resolved.toolUseId());
                }

                /**
                 * Une question structurée devient l'ÉTAT du tour (F-164 / SF-164-01), exactement comme
                 * une demande d'autorisation : un écran qui se branche après coup la retrouve encore en
                 * attente (aparté {@code question_state}), et peut y répondre depuis n'importe quel
                 * appareil.
                 */
                @Override
                public void onQuestion(AtelierQuestionRequest request) {
                    turn.publishQuestionRequest(new StreamQuestion(request.callId(),
                            request.form().questions(), request.timeoutMs()),
                            new PendingQuestion(request.callId(), questionsJson(request.form()),
                                    request.timeoutMs(), System.currentTimeMillis()));
                }

                @Override
                public void onQuestionResolved(AtelierQuestionResolved resolved) {
                    turn.publishQuestionResolved(
                            new StreamQuestionResolved(resolved.callId(), resolved.status(),
                                    resolved.defaults().isEmpty() ? null : resolved.defaults()),
                            resolved.callId());
                }

                /**
                 * Le poste vient de refuser un appel (F-97 / SF-97-02). L'instant est celui du
                 * SERVEUR : l'écran le compare au dernier battement connu, lui aussi en heure
                 * serveur, pour qu'un refus rejoué par le tampon du tour ne rende pas hors ligne un
                 * poste revenu depuis.
                 */
                @Override
                public void onRunnerOffline(UUID hostId) {
                    turn.publish("runner_offline",
                            new StreamRunnerOffline(hostId.toString(), System.currentTimeMillis()));
                }

                /**
                 * Les précisions déposées depuis la dernière étape (F-84 / SF-84-06) : la boucle les
                 * prend au début de l'étape suivante. Elles vivent dans le tour, pas dans le service.
                 */
                @Override
                public List<AtelierProgressListener.AtelierSteer> takeSteers() {
                    return turn.takeSteers().stream()
                            .map(steer -> new AtelierProgressListener.AtelierSteer(steer.steerId(),
                                    steer.text(), steer.queuedAtMs()))
                            .toList();
                }

                @Override
                public void onSteerApplied(AtelierProgressListener.AtelierSteer steer, int step) {
                    turn.publish(LiveTurn.STEER_APPLIED, new StreamSteerApplied(steer.steerId(), step));
                }
            };
            String demand = message;
            // Les pièces jointes ne valent que pour la PREMIÈRE demande du tour (F-169 / SF-169-02) :
            // un tour de suite ouvert par une précision (steer) n'en porte pas.
            List<UUID> attachments = attachedDepositIds;
            // F-231 / SF-231-06 : seule la PREMIÈRE demande est née à la voix — un tour de suite ouvert par une
            // précision ne l'est pas. La marque est posée ici, après le choix « tour neuf ou précision ».
            boolean voice = viaJarvis;
            for (;;) {
                if (voice) {
                    atelierChatService.markVoiceTurn(userId, workspaceId, chantier, heardBeforeCut);
                    voice = false;
                }
                AtelierChatResult result = atelierChatService.chatStreaming(
                        userId, workspaceId, chantier, demand, mode, listener, force, attachments);
                if (result.interrupted()) {
                    // L'interruption est le geste qui arrête VRAIMENT (cadrage F-84 §5) : aucune
                    // précision restée en file ne relance un tour derrière elle — mais aucune ne
                    // disparaît en silence non plus.
                    turn.publishSteersDropped(turn.sealAndDrain(), "interrupted");
                    turn.publish("done", StreamDone.of(result, false, labelOf(result, admin)));
                    break;
                }
                // Prendre la première précision restante OU sceller, en un seul geste : aucune
                // précision ne peut être acceptée entre les deux par un tour qui ne la lirait jamais.
                java.util.Optional<LiveTurn.Steer> followUp = turn.pollFollowUpOrSeal();
                turn.publish("done", StreamDone.of(result, followUp.isPresent(),
                        labelOf(result, admin)));
                if (followUp.isEmpty()) {
                    break;
                }
                // Arrivée pendant la réponse finale, elle n'a plus d'étape où être lue : elle ouvre
                // le TOUR DE SUITE, dans le même tour vivant — les vues branchées le suivent sans
                // se rebrancher, et l'écran le dit.
                turn.publish(LiveTurn.STEER_FOLLOWUP, new StreamSteerFollowUp(followUp.get().steerId()));
                log.info("Tour de suite ouvert par une précision (workspace={}, tour={})",
                        workspaceId, turn.turnId());
                demand = followUp.get().text();
                attachments = List.of();
            }
            outcome = "done";
        } catch (AtelierAccessDeniedException ex) {
            outcome = failTurn(turn, "forbidden");
        } catch (QuotaExceededException ex) {
            outcome = failTurn(turn, "quota_exceeded");
        } catch (NamedTurnRefusalException ex) {
            // F-244 / SF-244-03 — refus NOMMÉ avant tout appel ; la raison est la phrase que Jarvis dit.
            outcome = failTurn(turn, ex.code(), ex.getMessage());
        } catch (ByokKeyRequiredException ex) {
            // Offre BYOK sans clé (F-41 / SF-41-02) : refus nommé dans le flux, jamais `internal_error`.
            outcome = failTurn(turn, "byok_key_required");
        } catch (WorkspaceNotFoundException ex) {
            outcome = failTurn(turn, "workspace_not_found");
        } catch (fr.claudegateway.runner.door.RunnerNotReadyException ex) {
            // La porte du runner (F-161 / SF-161-01) est un refus NOMMÉ, pas une panne : l'écran doit
            // pouvoir dire lequel des deux motifs, et proposer « demander quand même ». Rangé dans
            // `internal_error`, il serait indiscernable d'un bogue — et la porte ferait plus de mal
            // que le tour qu'elle évite.
            outcome = failTurn(turn, ex.code(), ex.getMessage());
        } catch (AIProviderUnavailableException ex) {
            outcome = failTurn(turn, "provider_unavailable");
        } catch (AIProviderException ex) {
            outcome = failTurn(turn, "provider_error");
        } catch (RuntimeException ex) {
            log.warn("Échec inattendu de la boucle d'atelier ({})", ex.getClass().getSimpleName());
            outcome = failTurn(turn, "internal_error");
        } finally {
            // Le tour est fini : les spectateurs encore branchés voient leur flux se clore, et le
            // tour quitte le registre. C'est le SEUL endroit qui clôt un flux de tour.
            liveTurns.close(turn);
            // TOUTE fin de flux de tour laisse une ligne (F-84 / SF-84-04) — y compris une erreur
            // de pré-vol ou une panne, où la boucle n'a pas écrit son « Tour d'atelier terminé ».
            // Jamais le message ni la réponse : l'identifiant du tour et l'issue suffisent.
            log.info("Flux de tour clos (workspace={}, tour={}, événements={}, issue={})",
                    workspaceId, turn.turnId(), turn.cursor(), outcome);
        }
    }

    /**
     * Publie l'erreur nommée du tour et rend l'issue à journaliser. Les précisions restées en file
     * sont dites non prises en compte (F-84 / SF-84-06) — jamais perdues en silence.
     */
    private static String failTurn(LiveTurn turn, String code) {
        return failTurn(turn, code, null);
    }

    /** Même chose, en portant jusqu'à l'écran la raison précise du refus quand il y en a une. */
    private static String failTurn(LiveTurn turn, String code, String reason) {
        turn.publishSteersDropped(turn.sealAndDrain(), code);
        turn.publish("error", new StreamError(code, reason));
        return code;
    }

    /**
     * Le tour vivant de ce projet tourne chez un <b>pair</b> : l'envoi y devient une précision, et ce
     * flux suit le tour relayé (F-84 / SF-84-06).
     *
     * @return {@code true} si un pair a pris (ou refusé, file pleine) la précision — aucun tour ne
     *         doit alors être ouvert ici
     */
    private boolean steerRemoteTurn(SseEmitter emitter, UUID userId, UUID workspaceId, Integer chantier,
            String text) {
        Optional<SteerReceipt> receipt = remoteTurns.steerRemoteTurn(userId, workspaceId, chantier, text)
                .filter(r -> r.status() != SteerReceipt.Status.ENDED);
        if (receipt.isEmpty()) {
            return false;
        }
        SseTurnSubscriber sse = new SseTurnSubscriber(emitter);
        if (!receipt.get().accepted()) {
            sse.deliver(TurnAsides.error("too_many_steers"));
            sse.finish();
            return true;
        }
        if (sse.deliver(TurnAsides.steered(receipt.get().steerId(), receipt.get().turnId(), 0L, 0L))) {
            remoteTurns.streamRemoteTurn(userId, workspaceId, chantier, LiveTurn.FROM_START, sse);
        }
        sse.finish();
        return true;
    }

    /**
     * L'envoi est devenu une précision du tour vivant de ce pod (F-84 / SF-84-06) : ce flux dit
     * {@code steered}, puis rejoue <b>tout</b> le tour — l'écran qui envoie sans savoir qu'un tour
     * tourne n'en a rien vu — et suit son direct jusqu'à la fin. File pleine : refus nommé, et le tour
     * n'est pas touché.
     */
    private void followSteeredTurn(SseEmitter emitter, LiveTurnRegistry.Entry entry) {
        SseTurnSubscriber sse = new SseTurnSubscriber(emitter);
        LiveTurn turn = entry.turn();
        if (!entry.steered()) {
            sse.deliver(TurnAsides.error("too_many_steers"));
            sse.finish();
            return;
        }
        if (!sse.deliver(TurnAsides.steered(entry.receipt().steerId(), turn.turnId(), turn.cursor(),
                turn.startedAtMs()))) {
            return;
        }
        if (!turn.attach(sse, LiveTurn.FROM_START)) {
            sse.finish();
        }
    }

    /** Le plan tel qu'il part sur le fil : la liste complète, qui remplace la précédente. */
    private static StreamPlan streamPlan(fr.claudegateway.atelier.AtelierPlan plan) {
        return new StreamPlan(plan.steps().stream()
                .map(step -> new StreamPlanStep(step.title(), step.status().label()))
                .toList());
    }

    /**
     * Mapper dédié à la sérialisation du lot de questions pour l'état du tour (F-164 / SF-164-01).
     * Statique et réutilisé : sérialiser un tableau de records n'exige aucune configuration, et cela
     * évite d'ajouter une dépendance au constructeur du contrôleur.
     */
    private static final com.fasterxml.jackson.databind.ObjectMapper QUESTION_MAPPER =
            new com.fasterxml.jackson.databind.ObjectMapper();

    /** Le lot de questions sérialisé en JSON pour l'aparté {@code question_state} ; {@code "[]"} au pire. */
    private static String questionsJson(AtelierQuestionForm form) {
        try {
            return QUESTION_MAPPER.writeValueAsString(form.questions());
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            return "[]";
        }
    }


    /**
     * Un bloc riche relayé au fil de l'eau (F-89 / SF-89-02). Il porte le même {@code toolUseId} que
     * le bloc de transcription qui le rejouera au rechargement : l'écran remplace, il n'empile pas.
     */
    record StreamCard(String toolUseId, fr.claudegateway.teams.block.TeamsBlockCard card) {
    }

    /** Une page publiée relayée au fil de l'eau (F-109 / SF-109-03), rejouée par la transcription au rechargement. */
    record StreamPage(String toolUseId, fr.claudegateway.pages.PageBlock page) {
    }

    /** Les captures de preuve relayées au fil de l'eau (F-212 / SF-212-03), rejouées par la transcription. */
    record StreamProof(String toolUseId, fr.claudegateway.atelier.proof.ProofBlock proof) {
    }

    /** La galerie d'images relayée au fil de l'eau (F-278 / SF-278-01), rejouée par la transcription. */
    record StreamGallery(String toolUseId, fr.claudegateway.atelier.gallery.GalleryBlock gallery) {
    }

    /** La vidéo publiée relayée au fil de l'eau (F-213 / SF-213-01), rejouée par la transcription. */
    record StreamVideo(String toolUseId, fr.claudegateway.videos.VideoBlock video) {
    }

    /** Les sons publiés relayés au fil de l'eau (F-213 / SF-213-01), rejoués par la transcription. */
    record StreamAudio(String toolUseId, fr.claudegateway.videos.AudioBlock audio) {
    }

    /** La carte d'une attente relayée au fil de l'eau (F-175 / SF-175-05), rejouée par la transcription. */
    record StreamAttente(String toolUseId, fr.claudegateway.atelier.actions.AttenteBlock attente) {
    }

    /** Le bloc de passation relayé au fil de l'eau (F-179 / SF-179-01), rejoué par la transcription. */
    record StreamHandoff(String toolUseId, SubjectHandoff handoff) {
    }

    /** La carte de proposition de gouvernance relayée au fil de l'eau (F-177 / SF-177-02). */
    record StreamProposal(String toolUseId, fr.claudegateway.atelier.proposal.GovernanceProposalBlock proposal) {
    }

    /** La carte « Enregistrer ce besoin ? » relayée au fil de l'eau (F-205 / SF-205-01). */
    record StreamAppRequest(String toolUseId, fr.claudegateway.atelier.besoin.AppRequestBlock besoin) {
    }

    /**
     * Une question structurée relayée à l'écran (F-164 / SF-164-01). Elle porte le {@code callId} à
     * renvoyer pour répondre, le lot de questions, et le délai restant. Le rendu soigné (cartes, choix
     * tactiles, champ libre) est SF-164-02 ; ici, le contrat de flux suffit au test bout-en-bout.
     */
    record StreamQuestion(String callId, java.util.List<AtelierQuestionForm.Question> questions,
            long timeoutMs) {
    }

    /** La résolution d'une question (F-164 / SF-164-01) : {@code answered}/{@code timeout}/… — l'écran retire l'invite. */
    /**
     * Résolution d'une question relayée à l'écran. {@code defaults} (F-164 / SF-164-06, additif) n'est
     * émis qu'au timeout : les choix retenus par défaut, à afficher sur la carte.
     */
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    record StreamQuestionResolved(String callId, String status, java.util.List<String> defaults) {
    }

    /** Un courriel mis en file (F-110 / SF-110-02), même {@code toolUseId} que son bloc de transcription. */
    record StreamEmail(String toolUseId, fr.claudegateway.mail.ClientMailReceipt email) {
    }

    /** Le tour a pris la demande en main (F-84 / SF-84-04) ; {@code startedAt} en ms, heure serveur. */
    record StreamStarted(String turnId, long startedAt) {
    }

    /** Charges utiles JSON des événements SSE. */
    record StreamText(String text) {
    }

    /** Fragment de sortie de commande relayé au fil de l'eau (F-38 / SF-38-07). */
    record StreamOutput(String output) {
    }

    /**
     * Fin de tour relayée au client. Les quatre derniers champs sont <b>additifs</b>
     * (F-39 / SF-39-15) : un écran qui les ignore se comporte exactement comme avant.
     * {@code budgetReached} dit que le tour s'est arrêté sur le <b>plafond de consommation</b> du
     * message — jamais sur le budget de temps, qui dit déjà sa cause dans {@code reply}.
     *
     * <p>{@code followUp} (F-84 / SF-84-06, additif) : une précision arrivée pendant la réponse
     * finale ouvre aussitôt un tour de suite dans le même flux — ce {@code done} n'est pas la fin du
     * flux, et {@code steer_followup} le suit.</p>
     */
    record StreamDone(String reply, List<AtelierAction> actions, UUID messageId, long inputTokens,
            long outputTokens, long activeSeconds, boolean budgetReached, boolean followUp,
            String costEur, boolean planSubmitted,
            List<fr.claudegateway.atelier.nextsteps.NextStep> nextSteps,
            fr.claudegateway.atelier.nextsteps.ChantierAnchor.Progress nextStepsChantier,
            com.fasterxml.jackson.databind.JsonNode factCheck) {

        /**
         * <b>Le flux est le chemin nominal de l'écran</b> : c'est ici, et pas seulement dans la
         * réponse synchrone, que le coût doit voyager (F-133 / SF-133-02). Il reste {@code null}
         * pour un appelant qui n'est pas administrateur — le montant ne quitte pas le serveur.
         *
         * <p>{@code planSubmitted} (F-121 / SF-121-10, additif) : le modèle a soumis un plan à
         * approbation ce tour — l'écran propose « Approuver &amp; exécuter ».</p>
         */
        static StreamDone of(AtelierChatResult result, boolean followUp, String costEur) {
            return new StreamDone(result.reply(), result.actions(), result.messageId(),
                    result.inputTokens(), result.outputTokens(), result.activeSeconds(),
                    result.budgetReached(), followUp, costEur, result.planSubmitted(),
                    // F-192 / SF-192-01 (additif) : les suites proposées par l'agent — « Et maintenant ? ».
                    result.nextSteps(),
                    // F-196 / SF-196-01 (additif) : l'avancement du chantier guidé ouvert, sinon null.
                    result.nextStepsChantier(),
                    // F-304 / SF-304-03 (additif) : le contrôle des faits des messages prêts à partir, sinon null.
                    result.factCheck());
        }
    }

    /** Une précision a été lue par le modèle à l'étape {@code step} (F-84 / SF-84-06). */
    record StreamSteerApplied(String steerId, int step) {
    }

    /** Cette précision ouvre le tour de suite (F-84 / SF-84-06). */
    record StreamSteerFollowUp(String steerId) {
    }

    /** Consommation cumulée du tour, relayée au fil de l'eau (F-39 / SF-39-15). */
    /** Plan de travail relayé au fil de l'eau (F-39 / SF-39-13) : la liste COMPLÈTE à chaque fois. */
    record StreamPlan(List<StreamPlanStep> steps) {
    }

    /** Une étape du plan, telle que l'écran l'affiche. */
    record StreamPlanStep(String title, String status) {
    }

    record StreamProgress(long tokens) {
    }

    /**
     * Une transition de COMPACTION relayée à l'écran (F-162 / SF-162-03). {@code running} vrai =
     * démarrée (barre indéterminée) ; faux = terminée. {@code summarizedTurns} porte le nombre de tours
     * résumés à la fin (0 quand rien n'a été écrit, ou tant que la compaction tourne).
     */
    record StreamCompaction(boolean running, int summarizedTurns) {
    }

    /** Le repère du/des tour(s) retrouvé(s) par {@code recall} (F-162 / SF-162-03), ex. « tour 34 ». */
    record StreamRecall(String repere) {
    }

    /** Le poste du projet a refusé un appel (F-97 / SF-97-02) ; {@code at} en ms, heure serveur. */
    /** Le parcours du sujet a changé (F-208 / SF-208-02) : l'outil appliqué et le chantier visé. */
    record StreamJourney(String tool, Integer chantier) {
    }

    record StreamRunnerOffline(String hostId, long at) {
    }

    /**
     * Le refus nommé du tour. {@code reason} n'est renseigné que par les refus qui ont quelque chose
     * à dire de PRÉCIS — la porte du runner (F-161 / SF-161-01) nomme le poste et l'ancienneté du
     * dernier signe ; un code seul n'aurait pas pu les porter jusqu'à l'écran.
     */
    record StreamError(String error, String reason) {

        StreamError(String error) {
            this(error, null);
        }
    }
}
