package fr.claudegateway.teamsuia;

import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceService;
import fr.claudegateway.atelier.deposit.DepositResponse;
import fr.claudegateway.atelier.deposit.WorkspaceDepositService;

/**
 * <b>Le bouton « Teams » du sujet</b> (F-283 / SF-283-03) : lire la conversation Teams ouverte sur le poste du
 * sujet, ne garder que les messages <b>nouveaux</b> pour ce sujet, les retenir comme envoyés, et rendre le bloc à
 * insérer — avec une capture de la fenêtre déposée dans le sujet quand un message nouveau contient une image.
 *
 * <p>Isolation : le sujet par {@link WorkspaceService#requireOwned}, le poste par {@link TeamsUiaService} ; la
 * mémoire est lue et écrite sous {@code user_id} + {@code workspace_id}. Les messages sont retenus <b>au moment de
 * la collecte</b> (le geste « Teams » vaut intention d'envoi) ; « Tout insérer » ({@code all}) passe outre.</p>
 */
@Service
public class TeamsUiaCollectService {

    private static final Logger log = LoggerFactory.getLogger(TeamsUiaCollectService.class);

    static final int MAX_KEY = 300;
    static final int MAX_MESSAGE_ID = 200;
    static final long RETENTION_DAYS = 90;
    static final String NO_HOST = "Ce sujet n'est rattaché à aucun poste : Teams ne peut pas y être lu.";

    /** Ce que l'écran reçoit. {@code block} est {@code null} quand rien n'est nouveau. */
    public record CollectResult(String title, int newCount, int totalCount, String block,
            List<DepositResponse.DepositedFile> deposits, String imageNotice) {
    }

    private final WorkspaceService workspaceService;
    private final TeamsUiaService teamsUia;
    private final TeamsUiaSentMessageRepository sentRepository;
    private final WorkspaceDepositService depositService;

    public TeamsUiaCollectService(WorkspaceService workspaceService, TeamsUiaService teamsUia,
            TeamsUiaSentMessageRepository sentRepository, WorkspaceDepositService depositService) {
        this.workspaceService = workspaceService;
        this.teamsUia = teamsUia;
        this.sentRepository = sentRepository;
        this.depositService = depositService;
    }

    /** L'état du bouton pour ce sujet, sans appeler le poste. */
    public TeamsUiaService.Availability availability(UUID userId, UUID workspaceId) {
        Workspace workspace = workspaceService.requireOwned(userId, workspaceId);
        if (!hasHost(workspace)) {
            return null;
        }
        return teamsUia.availability(userId, workspace.getHostId());
    }

    /**
     * Lit et filtre.
     *
     * @param all  vrai : tous les messages visibles, sans filtre (« Tout insérer »)
     * @param origin libellé du journal du poste (« sujet », « raccourci »)
     * @throws TeamsUiaException lecture impossible (sujet sans poste, poste, runner, Teams)
     */
    public CollectResult collect(UUID userId, UUID workspaceId, boolean all, String origin) {
        Workspace workspace = workspaceService.requireOwned(userId, workspaceId);
        if (!hasHost(workspace)) {
            throw new TeamsUiaException("no_host", NO_HOST);
        }
        TeamsUiaConversation conversation = teamsUia.read(userId, workspace.getHostId(), origin);
        String key = conversationKey(conversation.title());
        Set<String> sent = all ? Set.of() : new HashSet<>(sentRepository.findMessageIds(userId, workspaceId, key));
        List<TeamsUiaConversation.Message> fresh = conversation.messages().stream()
                .filter(m -> !m.id().isBlank() && !sent.contains(clip(m.id(), MAX_MESSAGE_ID))).toList();
        if (fresh.isEmpty()) {
            return new CollectResult(conversation.title(), 0, conversation.messages().size(), null, List.of(), null);
        }
        remember(userId, workspaceId, key, fresh);

        List<DepositResponse.DepositedFile> deposits = List.of();
        String imageNotice = null;
        if (fresh.stream().anyMatch(TeamsUiaConversation.Message::hasImage)) {
            try {
                TeamsUiaService.Capture capture = teamsUia.capture(userId, workspace.getHostId(), origin);
                deposits = depositService.deposit(userId, workspaceId, List.of(new WorkspaceDepositService.IncomingFile(
                        "teams-capture.jpg", capture.mime(), capture.bytes()))).files();
            } catch (RuntimeException e) {
                imageNotice = "Image non jointe : " + (e.getMessage() == null ? "capture impossible." : e.getMessage());
            }
        }
        String block = TeamsUiaBlockFormatter.format(conversation.title(), fresh, !all);
        if (imageNotice != null) {
            block = block + "\n(" + imageNotice + ")";
        }
        return new CollectResult(conversation.title(), fresh.size(), conversation.messages().size(), block, deposits,
                imageNotice);
    }

    private void remember(UUID userId, UUID workspaceId, String key, List<TeamsUiaConversation.Message> fresh) {
        OffsetDateTime now = OffsetDateTime.now();
        Set<String> already = new HashSet<>(sentRepository.findMessageIds(userId, workspaceId, key));
        for (TeamsUiaConversation.Message message : fresh) {
            String id = clip(message.id(), MAX_MESSAGE_ID);
            if (!already.add(id)) {
                continue;
            }
            try {
                sentRepository.save(TeamsUiaSentMessage.builder().id(UUID.randomUUID()).userId(userId)
                        .workspaceId(workspaceId).conversationKey(key).messageId(id).sentAt(now).build());
            } catch (DataIntegrityViolationException e) {
                // Deux clics simultanés : l'autre l'a retenu, c'est ce qu'on voulait.
                log.debug("Message Teams déjà retenu (sujet={})", workspaceId);
            }
        }
    }

    /** Purge quotidienne de la mémoire au-delà de 90 jours. */
    @Scheduled(cron = "${app.teams-uia.purge-cron:0 40 3 * * *}")
    public void purge() {
        int removed = sentRepository.deleteOlderThan(OffsetDateTime.now().minusDays(RETENTION_DAYS));
        if (removed > 0) {
            log.info("Mémoire Teams : {} message(s) de plus de {} jours oubliés", removed, RETENTION_DAYS);
        }
    }

    static String conversationKey(String title) {
        String key = title == null ? "" : title.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        return clip(key.isEmpty() ? "conversation teams" : key, MAX_KEY);
    }

    private static boolean hasHost(Workspace workspace) {
        return workspace.isRunnerTarget() && workspace.getHostId() != null;
    }

    private static String clip(String value, int max) {
        return value.length() > max ? value.substring(0, max) : value;
    }
}
