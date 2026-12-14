package fr.claudegateway.teamsuia;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.WorkspaceService;
import fr.claudegateway.atelier.deposit.DepositConsumptionService;
import fr.claudegateway.atelier.deposit.DepositResponse;
import fr.claudegateway.atelier.deposit.WorkspaceDepositService;
import fr.claudegateway.runner.host.RunnerHostService;

/**
 * <b>Le bouton « Teams » du sujet</b> (F-283 / SF-283-03), devenu <b>aperçu puis envoi</b> (F-285 / SF-285-01).
 *
 * <ol>
 *   <li>{@link #collect} lit la conversation Teams ouverte sur le poste du sujet et enregistre une <b>collecte</b> :
 *       tous les messages visibles (chacun marqué nouveau ou non pour ce sujet), la sélection (les nouveaux, ou tous),
 *       le bloc texte de F-283 et la capture si une image est sélectionnée. <b>Rien n'est consommé.</b></li>
 *   <li>{@link #commit} est appelé à l'<b>envoi</b> du message du sujet : c'est lui qui retient les messages comme
 *       envoyés et passe la collecte {@code SENT} ; {@link #cancel} l'abandonne sans rien consommer.</li>
 *   <li>Garde-fou du mauvais sujet (D3) : la collecte dit dans quel sujet la conversation est partie en dernier.</li>
 * </ol>
 *
 * <p>Isolation : le sujet par {@link WorkspaceService#requireOwned}, le poste par {@link TeamsUiaService} ; mémoire
 * et collectes sont lues et écrites sous {@code user_id} + {@code workspace_id}.</p>
 */
@Service
public class TeamsUiaCollectService {

    private static final Logger log = LoggerFactory.getLogger(TeamsUiaCollectService.class);

    static final int MAX_KEY = 300;
    static final int MAX_TITLE = 500;
    static final int MAX_MESSAGE_ID = 200;
    static final int MAX_STORED_MESSAGES = 200;
    static final long RETENTION_DAYS = 90;
    static final long UNSENT_RETENTION_DAYS = 7;
    static final String NO_HOST = "Ce sujet n'est rattaché à aucun poste : Teams ne peut pas y être lu.";
    static final String NOT_FOUND = "Aperçu Teams introuvable.";
    static final String CLOSED = "Cet aperçu a déjà été envoyé ou annulé.";

    /** F-298 : depuis le dernier envoi à ce sujet (défaut du bouton). */
    public static final String SCOPE_LAST_READ = "last_read";
    /** F-298 : ce qui est à l'écran, sans défilement (F-283). */
    public static final String SCOPE_SCREEN = TeamsUiaService.SCOPE_SCREEN;
    /** F-298 : depuis minuit (heure du poste). */
    public static final String SCOPE_TODAY = "today";
    /** F-298 : les 50 derniers messages. */
    public static final String SCOPE_LAST50 = "last50";
    public static final Set<String> SCOPES = Set.of(SCOPE_LAST_READ, SCOPE_SCREEN, SCOPE_TODAY, SCOPE_LAST50);
    /** F-298 : portée de lecture inconnue (400). */
    public static final class InvalidScopeException extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        InvalidScopeException() {
            super("Portée inconnue : last_read, screen, today ou last50.");
        }
    }

    /** F-298 : au plus ce nombre d'identifiants déjà envoyés passés au runner (arrêt de « dernière lecture »). */
    static final int MAX_KNOWN_IDS = 200;

    /**
     * Un message tel que l'aperçu et la carte le montrent.
     *
     * @param time  l'heure courte (« 02/12 10:39 »), celle du bloc
     * @param fresh pas encore envoyé à ce sujet
     */
    public record PreviewMessage(String id, String author, boolean mine, String timestamp, String timestampIso,
            String time, String text, List<String> links, boolean hasImage, boolean fresh) {

        public PreviewMessage {
            links = links == null ? List.of() : List.copyOf(links);
        }
    }

    /** Le sujet où cette conversation est partie en dernier, quand ce n'est pas le sujet courant (D3). */
    public record UsualSubject(UUID id, String name) {
    }

    /**
     * Ce que l'écran reçoit. Champs de F-283 conservés ; {@code block} est {@code null} quand rien n'est sélectionné.
     * {@code messages} = les messages <b>sélectionnés</b> (ceux qui partiront).
     */
    public record CollectResult(UUID id, String title, int newCount, int totalCount, String block,
            List<DepositResponse.DepositedFile> deposits, String imageNotice, List<PreviewMessage> messages,
            UsualSubject usualSubject, boolean includeAll, String status, String origin, OffsetDateTime createdAt,
            HistoryView history) {

        /** Sans trace de remontée (collectes relues, cartes du raccourci). */
        public CollectResult(UUID id, String title, int newCount, int totalCount, String block,
                List<DepositResponse.DepositedFile> deposits, String imageNotice, List<PreviewMessage> messages,
                UsualSubject usualSubject, boolean includeAll, String status, String origin,
                OffsetDateTime createdAt) {
            this(id, title, newCount, totalCount, block, deposits, imageNotice, messages, usualSubject, includeAll,
                    status, origin, createdAt, null);
        }

        CollectResult withHistory(HistoryView view) {
            return new CollectResult(id, title, newCount, totalCount, block, deposits, imageNotice, messages,
                    usualSubject, includeAll, status, origin, createdAt, view);
        }
    }

    /**
     * F-298 / SF-298-01 — ce que la lecture a fait, pour l'écran : portée, messages récupérés (et leur étendue),
     * pourquoi elle s'est arrêtée, et l'effet visible sur Teams (défilement puis retour en bas).
     *
     * @param count     messages récupérés (sélectionnés ou non)
     * @param fromIso   horodatage du plus ancien, {@code yyyy-MM-ddTHH:mm}, ou {@code null}
     * @param toIso     horodatage du plus récent, ou {@code null}
     * @param stopLabel la raison d'arrêt, en clair
     * @param trace     l'effet visible sur Teams, en clair ({@code null} si Teams n'a pas défilé)
     * @param notice    à montrer : l'historique n'a pas pu être remonté (runner ancien), sinon {@code null}
     */
    public record HistoryView(String scope, int count, String fromIso, String toIso, boolean scrolled, int steps,
            boolean restored, String stop, String stopLabel, String trace, String notice) {
    }

    private final WorkspaceService workspaceService;
    private final WorkspaceRepository workspaceRepository;
    private final TeamsUiaService teamsUia;
    private final TeamsUiaSentMessageRepository sentRepository;
    private final TeamsUiaCollectionRepository collectionRepository;
    private final WorkspaceDepositService depositService;
    private final DepositConsumptionService depositConsumption;
    private final RunnerHostService hostService;
    private final ObjectMapper objectMapper;

    public TeamsUiaCollectService(WorkspaceService workspaceService, WorkspaceRepository workspaceRepository,
            TeamsUiaService teamsUia, TeamsUiaSentMessageRepository sentRepository,
            TeamsUiaCollectionRepository collectionRepository, WorkspaceDepositService depositService,
            DepositConsumptionService depositConsumption, RunnerHostService hostService, ObjectMapper objectMapper) {
        this.workspaceService = workspaceService;
        this.workspaceRepository = workspaceRepository;
        this.teamsUia = teamsUia;
        this.sentRepository = sentRepository;
        this.collectionRepository = collectionRepository;
        this.depositService = depositService;
        this.depositConsumption = depositConsumption;
        this.hostService = hostService;
        this.objectMapper = objectMapper;
    }

    /** L'état du bouton pour ce sujet, sans appeler le poste. */
    public TeamsUiaService.Availability availability(UUID userId, UUID workspaceId) {
        Workspace workspace = workspaceService.requireOwned(userId, workspaceId);
        if (!hasHost(workspace)) {
            return null;
        }
        return teamsUia.availability(userId, workspace.getHostId());
    }

    /** Le nom du poste du sujet (« Lecture de Teams sur … »), ou {@code null}. */
    public String hostName(UUID userId, UUID workspaceId) {
        Workspace workspace = workspaceService.requireOwned(userId, workspaceId);
        if (!hasHost(workspace)) {
            return null;
        }
        try {
            return hostService.requireOwned(userId, workspace.getHostId()).getName();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * Lit la conversation et enregistre un aperçu (rien n'est consommé).
     *
     * @param all    vrai : tous les messages visibles sont sélectionnés (« Tout inclure »)
     * @param origin libellé du journal du poste (« sujet », « raccourci »)
     * @throws TeamsUiaException lecture impossible (sujet sans poste, poste, runner, Teams)
     */
    public CollectResult collect(UUID userId, UUID workspaceId, boolean all, String origin) {
        return collect(userId, workspaceId, all, origin, TeamsUiaCollection.STATUS_PREVIEW);
    }

    /**
     * Même lecture, avec le statut de la collecte : {@code PREVIEW} (bouton du sujet) ou {@code PENDING} (carte du
     * raccourci, à valider — SF-285-03).
     */
    public CollectResult collect(UUID userId, UUID workspaceId, boolean all, String origin, String status) {
        return collect(userId, workspaceId, all, origin, status, SCOPE_SCREEN);
    }

    /**
     * F-298 / SF-298-01 — même lecture, avec la <b>portée</b> : {@value #SCOPE_LAST_READ} (défaut du bouton, remonte
     * jusqu'au dernier message envoyé à ce sujet), {@value #SCOPE_SCREEN} (l'écran, F-283), {@value #SCOPE_TODAY} et
     * {@value #SCOPE_LAST50} (portées explicites : tout ce qu'elles ramènent est sélectionné).
     *
     * @throws InvalidScopeException portée inconnue
     */
    public CollectResult collect(UUID userId, UUID workspaceId, boolean all, String origin, String status,
            String scope) {
        String wanted = scope == null || scope.isBlank() ? SCOPE_SCREEN : scope.strip().toLowerCase(Locale.ROOT);
        if (!SCOPES.contains(wanted)) {
            throw new InvalidScopeException();
        }
        Workspace workspace = workspaceService.requireOwned(userId, workspaceId);
        if (!hasHost(workspace)) {
            throw new TeamsUiaException("no_host", NO_HOST);
        }
        List<String> known = SCOPE_LAST_READ.equals(wanted)
                ? sentRepository.findTop200ByUserIdAndWorkspaceIdOrderBySentAtDesc(userId, workspaceId).stream()
                        .map(TeamsUiaSentMessage::getMessageId).limit(MAX_KNOWN_IDS).toList()
                : List.of();
        TeamsUiaConversation conversation = SCOPE_SCREEN.equals(wanted)
                ? teamsUia.read(userId, workspace.getHostId(), origin)
                : teamsUia.read(userId, workspace.getHostId(), origin, wanted, known);
        // Les portées explicites (« aujourd'hui », « les 50 derniers ») sélectionnent tout ce qu'elles ramènent.
        boolean includeAll = all || SCOPE_TODAY.equals(wanted) || SCOPE_LAST50.equals(wanted);
        String key = conversationKey(conversation.title());
        Set<String> sent = new HashSet<>(sentRepository.findMessageIds(userId, workspaceId, key));
        List<PreviewMessage> visible = new ArrayList<>();
        for (TeamsUiaConversation.Message m : conversation.messages()) {
            boolean fresh = !m.id().isBlank() && !sent.contains(clip(m.id(), MAX_MESSAGE_ID));
            visible.add(toPreview(m, fresh));
        }
        if (visible.size() > MAX_STORED_MESSAGES) {
            visible = new ArrayList<>(visible.subList(visible.size() - MAX_STORED_MESSAGES, visible.size()));
        }
        TeamsUiaCollection row = TeamsUiaCollection.builder().id(UUID.randomUUID()).userId(userId)
                .workspaceId(workspaceId).conversationKey(key).title(clip(titleOf(conversation.title()), MAX_TITLE))
                .origin("raccourci".equals(origin) ? TeamsUiaCollection.ORIGIN_HOTKEY
                        : TeamsUiaCollection.ORIGIN_SUBJECT)
                .status(status).includeAll(includeAll).totalCount(conversation.messages().size())
                .messagesJson(write(visible)).createdAt(OffsetDateTime.now()).build();
        select(row, workspace, visible, origin);
        if (TeamsUiaCollection.STATUS_PENDING.equals(status)) {
            supersedePending(userId, workspaceId, key);
        }
        collectionRepository.save(row);
        CollectResult result = view(row, workspaceId);
        return SCOPE_SCREEN.equals(wanted) && conversation.history() == null ? result
                : result.withHistory(historyView(wanted, conversation, visible));
    }

    /** F-298 — la vue de la remontée : étendue des messages récupérés, raison d'arrêt et effet visible, en clair. */
    static HistoryView historyView(String scope, TeamsUiaConversation conversation, List<PreviewMessage> visible) {
        TeamsUiaConversation.History h = conversation.history();
        String from = visible.stream().map(PreviewMessage::timestampIso).filter(t -> t != null && !t.isBlank())
                .findFirst().orElse(null);
        String to = null;
        for (PreviewMessage m : visible) {
            if (m.timestampIso() != null && !m.timestampIso().isBlank()) {
                to = m.timestampIso();
            }
        }
        if (h == null) {
            return new HistoryView(scope, visible.size(), from, to, false, 0, true, "screen", null, null, null);
        }
        String trace = null;
        if (h.scrolled()) {
            String steps = h.steps() + " pas";
            trace = h.restored() ? "Teams a défilé vers le haut (" + steps + ") puis la vue a été remise en bas."
                    : "Teams a défilé vers le haut (" + steps + ") ; la vue n'a pas pu être remise en bas :"
                            + " faites-la redescendre dans Teams.";
        }
        return new HistoryView(scope, visible.size(), from, to, h.scrolled(), h.steps(), h.restored(), h.stop(),
                stopLabel(h.stop()), trace, h.notice());
    }

    static String stopLabel(String stop) {
        return switch (stop == null ? "" : stop) {
            case "known" -> "arrivé au dernier message déjà envoyé à ce sujet";
            case "floor" -> "arrivé à la limite de date";
            case "max" -> "plafond de messages atteint";
            case "steps" -> "plafond de 30 pas de défilement atteint";
            case "time" -> "plafond d'une minute de défilement atteint";
            case "top" -> "début de la conversation atteint";
            case "gap" -> "arrêt : Teams a sauté des messages en défilant";
            case "no_scroll" -> "Teams ne se laisse pas défiler : messages de l'écran seulement";
            case "error" -> "défilement interrompu par une erreur";
            case "update_runner" -> "runner à mettre à jour : messages de l'écran seulement";
            default -> null;
        };
    }

    /**
     * F-285 / SF-285-03 — un nouvel appui sur la même conversation remplace la carte encore en attente : deux cartes
     * ne doivent pas faire partir deux fois les mêmes messages. L'ancienne est écartée (rien consommé).
     */
    private void supersedePending(UUID userId, UUID workspaceId, String conversationKey) {
        for (TeamsUiaCollection older : collectionRepository.findByUserIdAndWorkspaceIdAndStatusOrderByCreatedAtAsc(
                userId, workspaceId, TeamsUiaCollection.STATUS_PENDING)) {
            if (conversationKey.equals(older.getConversationKey())) {
                discard(userId, workspaceId, older);
            }
        }
    }

    /**
     * F-285 / SF-285-03 — les cartes du raccourci en attente de validation dans ce sujet (les plus anciennes
     * d'abord). Sujet d'autrui : 404 (comme partout).
     */
    public List<CollectResult> pending(UUID userId, UUID workspaceId) {
        workspaceService.requireOwned(userId, workspaceId);
        return collectionRepository.findByUserIdAndWorkspaceIdAndStatusOrderByCreatedAtAsc(userId, workspaceId,
                        TeamsUiaCollection.STATUS_PENDING).stream()
                .filter(row -> row.getNewCount() > 0 && row.getBlock() != null)
                .map(row -> view(row, workspaceId)).toList();
    }

    /** F-285 / SF-285-03 — une carte en attente de ce compte et de ce sujet, sinon 404 / 409. */
    public CollectResult requirePending(UUID userId, UUID workspaceId, UUID collectionId) {
        workspaceService.requireOwned(userId, workspaceId);
        TeamsUiaCollection row = requireOpen(userId, workspaceId, collectionId);
        if (!TeamsUiaCollection.STATUS_PENDING.equals(row.getStatus())) {
            throw new TeamsUiaException("closed", CLOSED);
        }
        return view(row, workspaceId);
    }

    /** F-285 / SF-285-03 — le sujet d'une collecte du compte (validation depuis le poste), sinon 404. */
    public UUID workspaceOf(UUID userId, UUID collectionId) {
        return collectionRepository.findByIdAndUserId(collectionId, userId)
                .map(TeamsUiaCollection::getWorkspaceId)
                .orElseThrow(() -> new TeamsUiaCollectionNotFoundException(NOT_FOUND));
    }

    /**
     * « Tout inclure » : la sélection devient tous les messages visibles, sans relire Teams (capture prise si une
     * image entre dans la sélection et qu'aucune ne l'est encore).
     */
    public CollectResult includeAll(UUID userId, UUID workspaceId, UUID collectionId) {
        Workspace workspace = workspaceService.requireOwned(userId, workspaceId);
        TeamsUiaCollection row = requireOpen(userId, workspaceId, collectionId);
        if (!row.isIncludeAll()) {
            row.setIncludeAll(true);
            select(row, workspace, readMessages(row), "sujet");
            collectionRepository.save(row);
        }
        return view(row, workspaceId);
    }

    /** Annule un aperçu : rien n'est consommé ; ses captures ne repartiront pas au tour suivant. */
    public void cancel(UUID userId, UUID workspaceId, UUID collectionId) {
        workspaceService.requireOwned(userId, workspaceId);
        discard(userId, workspaceId, requireOpen(userId, workspaceId, collectionId));
    }

    /** Écarte une collecte ouverte : statut annulé, captures consommées (elles ne repartiront pas au tour suivant). */
    private void discard(UUID userId, UUID workspaceId, TeamsUiaCollection row) {
        row.setStatus(TeamsUiaCollection.STATUS_CANCELLED);
        collectionRepository.save(row);
        List<UUID> captures = readDeposits(row).stream().map(DepositResponse.DepositedFile::id).toList();
        if (!captures.isEmpty()) {
            depositConsumption.consumeForMessage(userId, workspaceId, captures);
        }
    }

    /**
     * <b>L'envoi</b> (D2) : retient comme envoyés les messages sélectionnés de cette collecte et la passe {@code SENT}.
     * Une collecte d'autrui, d'un autre sujet, inconnue ou déjà envoyée est <b>ignorée</b> (le message part quand
     * même, sans carte ni consommation).
     *
     * <p>Une collecte <b>déjà envoyée</b> de ce compte et de ce sujet reste rattachable sans être consommée deux fois :
     * c'est le cas d'une précision refusée parce que le tour venait de finir, que l'écran renvoie aussitôt comme un
     * message (F-84 / SF-84-06).</p>
     *
     * @return vrai si le message peut porter la carte de cette collecte (envoyée par cet appel ou déjà envoyée)
     */
    public boolean commit(UUID userId, UUID workspaceId, UUID collectionId) {
        if (userId == null || workspaceId == null || collectionId == null) {
            return false;
        }
        TeamsUiaCollection row = collectionRepository.findByIdAndUserIdAndWorkspaceId(collectionId, userId,
                workspaceId).orElse(null);
        if (row == null || TeamsUiaCollection.STATUS_CANCELLED.equals(row.getStatus())) {
            return false;
        }
        if (!row.isOpen()) {
            return true; // déjà envoyée : la carte suit, rien n'est consommé deux fois
        }
        if (collectionRepository.markSent(collectionId, userId, workspaceId, OffsetDateTime.now()) != 1) {
            return true; // un envoi concurrent vient de l'envoyer
        }
        List<String> ids = readMessages(row).stream().filter(m -> row.isIncludeAll() || m.fresh())
                .map(PreviewMessage::id).filter(id -> id != null && !id.isBlank()).toList();
        remember(userId, workspaceId, row.getConversationKey(), ids);
        return true;
    }

    /** Les cartes des messages du fil (un lot, filtré {@code user_id} + {@code workspace_id}). */
    public Map<UUID, TeamsUiaCard> cards(UUID userId, UUID workspaceId, Collection<UUID> collectionIds) {
        Map<UUID, TeamsUiaCard> out = new HashMap<>();
        if (collectionIds == null || collectionIds.isEmpty()) {
            return out;
        }
        for (TeamsUiaCollection row : collectionRepository.findByUserIdAndWorkspaceIdAndIdIn(userId, workspaceId,
                collectionIds)) {
            out.put(row.getId(), card(row));
        }
        return out;
    }

    /** La carte d'une collecte : ses messages sélectionnés, en lecture seule. */
    TeamsUiaCard card(TeamsUiaCollection row) {
        return new TeamsUiaCard(row.getId(), row.getTitle(), row.getOrigin(), row.getNewCount(), row.isIncludeAll(),
                selected(row), row.getBlock(),
                readDeposits(row).stream().map(DepositResponse.DepositedFile::path).toList(), row.getImageNotice());
    }

    /** La vue d'une collecte pour l'écran (aperçu ou carte en attente). */
    public CollectResult view(TeamsUiaCollection row, UUID currentWorkspaceId) {
        return new CollectResult(row.getId(), row.getTitle(), row.getNewCount(), row.getTotalCount(), row.getBlock(),
                readDeposits(row), row.getImageNotice(), selected(row),
                usualSubject(row.getUserId(), row.getConversationKey(), currentWorkspaceId), row.isIncludeAll(),
                row.getStatus(), row.getOrigin(), row.getCreatedAt(), null);
    }

    /** Le sujet où la conversation est partie en dernier, s'il diffère du sujet courant (D3). */
    UsualSubject usualSubject(UUID userId, String conversationKey, UUID currentWorkspaceId) {
        return sentRepository.findFirstByUserIdAndConversationKeyOrderBySentAtDesc(userId, conversationKey)
                .filter(last -> !last.getWorkspaceId().equals(currentWorkspaceId))
                .flatMap(last -> workspaceRepository.findByIdAndUserId(last.getWorkspaceId(), userId))
                .map(w -> new UsualSubject(w.getId(), w.getName()))
                .orElse(null);
    }

    /** Une collecte ouverte de ce sujet et de ce compte, sinon 404 / 409. */
    TeamsUiaCollection requireOpen(UUID userId, UUID workspaceId, UUID collectionId) {
        TeamsUiaCollection row = collectionRepository.findByIdAndUserIdAndWorkspaceId(collectionId, userId,
                workspaceId).orElseThrow(() -> new TeamsUiaCollectionNotFoundException(NOT_FOUND));
        if (!row.isOpen()) {
            throw new TeamsUiaException("closed", CLOSED);
        }
        return row;
    }

    /** Calcule la sélection, le bloc et la capture de la collecte. */
    private void select(TeamsUiaCollection row, Workspace workspace, List<PreviewMessage> visible, String origin) {
        List<PreviewMessage> chosen = visible.stream().filter(m -> row.isIncludeAll() || m.fresh()).toList();
        row.setNewCount(chosen.size());
        if (chosen.isEmpty()) {
            row.setBlock(null);
            return;
        }
        String imageNotice = row.getImageNotice();
        List<DepositResponse.DepositedFile> deposits = readDeposits(row);
        if (deposits.isEmpty() && imageNotice == null && chosen.stream().anyMatch(PreviewMessage::hasImage)) {
            try {
                TeamsUiaService.Capture capture = teamsUia.capture(row.getUserId(), workspace.getHostId(), origin);
                deposits = depositService.deposit(row.getUserId(), row.getWorkspaceId(),
                        List.of(new WorkspaceDepositService.IncomingFile("teams-capture.jpg", capture.mime(),
                                capture.bytes()))).files();
                row.setDepositsJson(write(deposits));
            } catch (RuntimeException e) {
                imageNotice = clip("Image non jointe : "
                        + (e.getMessage() == null ? "capture impossible." : e.getMessage()), 500);
                row.setImageNotice(imageNotice);
            }
        }
        String block = TeamsUiaBlockFormatter.format(row.getTitle(), chosen.stream().map(TeamsUiaCollectService::toMessage)
                .toList(), !row.isIncludeAll());
        if (imageNotice != null) {
            block = block + "\n(" + imageNotice + ")";
        }
        row.setBlock(block);
    }

    private List<PreviewMessage> selected(TeamsUiaCollection row) {
        if (row.getBlock() == null) {
            return List.of();
        }
        return readMessages(row).stream().filter(m -> row.isIncludeAll() || m.fresh()).toList();
    }

    private void remember(UUID userId, UUID workspaceId, String key, List<String> messageIds) {
        OffsetDateTime now = OffsetDateTime.now();
        Set<String> already = new HashSet<>(sentRepository.findMessageIds(userId, workspaceId, key));
        for (String raw : messageIds) {
            String id = clip(raw, MAX_MESSAGE_ID);
            if (!already.add(id)) {
                continue;
            }
            try {
                sentRepository.save(TeamsUiaSentMessage.builder().id(UUID.randomUUID()).userId(userId)
                        .workspaceId(workspaceId).conversationKey(key).messageId(id).sentAt(now).build());
            } catch (DataIntegrityViolationException e) {
                // Deux envois simultanés : l'autre l'a retenu, c'est ce qu'on voulait.
                log.debug("Message Teams déjà retenu (sujet={})", workspaceId);
            }
        }
    }

    /** Purge quotidienne : mémoire au-delà de 90 jours, collectes non envoyées au-delà de 7 jours. */
    @Scheduled(cron = "${app.teams-uia.purge-cron:0 40 3 * * *}")
    public void purge() {
        int removed = sentRepository.deleteOlderThan(OffsetDateTime.now().minusDays(RETENTION_DAYS));
        if (removed > 0) {
            log.info("Mémoire Teams : {} message(s) de plus de {} jours oubliés", removed, RETENTION_DAYS);
        }
        int dropped = collectionRepository.deleteUnsentOlderThan(
                OffsetDateTime.now().minusDays(UNSENT_RETENTION_DAYS));
        if (dropped > 0) {
            log.info("Aperçus Teams : {} collecte(s) non envoyée(s) oubliée(s)", dropped);
        }
    }

    static String conversationKey(String title) {
        String key = title == null ? "" : title.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        return clip(key.isEmpty() ? "conversation teams" : key, MAX_KEY);
    }

    private static String titleOf(String title) {
        return title == null || title.isBlank() ? "Conversation Teams" : title;
    }

    static PreviewMessage toPreview(TeamsUiaConversation.Message m, boolean fresh) {
        return new PreviewMessage(m.id(), m.author(), m.mine(), m.timestamp(), m.timestampIso(),
                TeamsUiaBlockFormatter.when(m), m.text(), m.links(), m.hasImage(), fresh);
    }

    private static TeamsUiaConversation.Message toMessage(PreviewMessage m) {
        return new TeamsUiaConversation.Message(m.id(), m.author(), m.mine(), m.timestamp(), m.timestampIso(),
                m.text(), m.links(), m.hasImage());
    }

    private List<PreviewMessage> readMessages(TeamsUiaCollection row) {
        try {
            List<PreviewMessage> list = objectMapper.readValue(row.getMessagesJson(),
                    new TypeReference<List<PreviewMessage>>() { });
            return list == null ? List.of() : list;
        } catch (JsonProcessingException | IllegalArgumentException e) {
            log.warn("Collecte Teams illisible (id={})", row.getId());
            return List.of();
        }
    }

    private List<DepositResponse.DepositedFile> readDeposits(TeamsUiaCollection row) {
        if (row.getDepositsJson() == null || row.getDepositsJson().isBlank()) {
            return List.of();
        }
        try {
            List<DepositResponse.DepositedFile> list = objectMapper.readValue(row.getDepositsJson(),
                    new TypeReference<List<DepositResponse.DepositedFile>>() { });
            return list == null ? List.of() : list;
        } catch (JsonProcessingException | IllegalArgumentException e) {
            return List.of();
        }
    }

    private String write(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Collecte Teams non sérialisable", e);
        }
    }

    private static boolean hasHost(Workspace workspace) {
        return workspace.isRunnerTarget() && workspace.getHostId() != null;
    }

    private static String clip(String value, int max) {
        return value.length() > max ? value.substring(0, max) : value;
    }
}
