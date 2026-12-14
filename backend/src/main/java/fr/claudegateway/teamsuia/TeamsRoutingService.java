package fr.claudegateway.teamsuia;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import fr.claudegateway.atelier.AtelierMessageRepository;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.WorkspaceService;

/**
 * <b>Ventiler Teams vers les sujets</b> (F-300 / SF-300-01) — propose, pour chaque conversation d'un relevé des non lues
 * fait dans le terminal du poste, un sujet de destination, et trace chaque proposition.
 *
 * <p>Sources, dans l'ordre : (a) la <b>mémoire</b> — dernière décision du PO pour cette conversation, sinon dernier
 * envoi ({@code teams_uia_sent_messages}) ; (b) les <b>tickets</b> cités, seulement ceux qu'un seul sujet cite dans son
 * fil depuis 60 jours. En désaccord, la mémoire l'emporte et l'indice le dit. Rien : « à ranger ». Aucun appel au
 * modèle ici (l'analyse de l'agent est SF-300-05).</p>
 *
 * <p>Isolation : terminal du compte ({@code requireOwned}), candidats = sujets du compte sur le même poste ; toute
 * lecture filtre {@code user_id}.</p>
 */
@Service
public class TeamsRoutingService {

    /** Une clé de ticket (ECS-1838, SECU-1597, ER1J-588483…). */
    static final Pattern TICKET = Pattern.compile("\\b([A-Z][A-Z0-9]{1,9}-[0-9]{2,7})\\b");
    static final int MAX_TICKETS = 20;
    static final int TICKET_WINDOW_DAYS = 60;
    /** Messages lus au plus par ticket pour vérifier la citation mot pour mot. */
    static final int MAX_CITING_MESSAGES = 200;
    static final int MAX_EVIDENCE = 1000;
    static final String NOT_UNREAD = "Seul un relevé de toutes les conversations non lues se ventile.";
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM", Locale.FRANCE)
            .withZone(ZoneId.of("Europe/Paris"));

    public record SubjectRef(UUID id, String name) {
    }

    /** Une proposition, telle que l'écran la montre. */
    public record ProposalView(UUID id, String conversation, int messageCount, SubjectRef proposed, String source,
            String evidence, String decision, SubjectRef finalSubject, boolean deposited) {
    }

    /** SF-300-02 — un choix du PO : le sujet retenu pour une proposition, nul = à ranger. */
    public record Choice(UUID proposalId, UUID workspaceId) {
    }

    /** SF-300-02 — le mode de ventilation du poste. */
    public record SettingsView(boolean direct, boolean autoProcess) {
    }

    /** Les propositions d'un relevé et les sujets entre lesquels choisir (« changer »). */
    public record RoutingView(UUID collectionId, List<ProposalView> proposals, List<SubjectRef> subjects) {
    }

    private final WorkspaceService workspaceService;
    private final WorkspaceRepository workspaces;
    private final TeamsUiaCollectionRepository collections;
    private final TeamsUiaSentMessageRepository sent;
    private final TeamsRoutingProposalRepository proposals;
    private final AtelierMessageRepository messages;
    private final ObjectMapper objectMapper;
    private final TeamsUiaCollectService collectService;
    private final TeamsRoutingSettingsRepository settings;

    public TeamsRoutingService(WorkspaceService workspaceService, WorkspaceRepository workspaces,
            TeamsUiaCollectionRepository collections, TeamsUiaSentMessageRepository sent,
            TeamsRoutingProposalRepository proposals, AtelierMessageRepository messages, ObjectMapper objectMapper,
            TeamsUiaCollectService collectService, TeamsRoutingSettingsRepository settings) {
        this.collectService = collectService;
        this.settings = settings;
        this.workspaceService = workspaceService;
        this.workspaces = workspaces;
        this.collections = collections;
        this.sent = sent;
        this.proposals = proposals;
        this.messages = messages;
        this.objectMapper = objectMapper;
    }

    /**
     * Les propositions du relevé {@code collectionId} : calculées et enregistrées au premier appel, rendues telles
     * quelles ensuite.
     *
     * @throws TeamsUiaException                    hors terminal du poste, ou collecte qui n'est pas un relevé des non lues
     * @throws TeamsUiaCollectionNotFoundException collecte inconnue de ce terminal et de ce compte
     */
    @Transactional
    public RoutingView proposals(UUID userId, UUID workspaceId, UUID collectionId) {
        Workspace central = workspaceService.requireOwned(userId, workspaceId);
        TeamsUiaCollectService.requireCentral(central);
        TeamsUiaCollection row = collections.findByIdAndUserIdAndWorkspaceId(collectionId, userId, workspaceId)
                .orElseThrow(() -> new TeamsUiaCollectionNotFoundException(TeamsUiaCollectService.NOT_FOUND));
        if (!TeamsUiaCollectService.UNREAD_KEY.equals(row.getConversationKey())) {
            throw new TeamsUiaException("not_unread", NOT_UNREAD);
        }
        List<Workspace> candidates = candidates(userId, central.getHostId());
        List<TeamsRoutingProposal> rows = proposals.findByUserIdAndCollectionIdOrderByPositionAsc(userId, collectionId);
        if (rows.isEmpty()) {
            rows = compute(userId, central, row, candidates);
            proposals.saveAll(rows);
        }
        return view(collectionId, rows, candidates);
    }

    static final int MAX_CHOICES = 50;
    static final String INVALID_SUBJECT = "Ce sujet n'est pas un sujet de ce poste.";
    static final String ALREADY_SENT = "Cette conversation a déjà été traitée dans son sujet.";
    static final String NOT_DIRECT = "La ventilation directe n'est pas activée pour ce poste.";

    /** SF-300-02 — choix invalide (400). */
    public static final class InvalidChoiceException extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;
        private final String code;

        InvalidChoiceException(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    /**
     * F-300 / SF-300-02 — enregistre la décision du PO pour chaque proposition et dépose la conversation dans le sujet
     * retenu (carte en attente, comme une capture 💬 du sujet). Une proposition déjà décidée se redécide tant que sa
     * carte est en attente (la carte est annulée puis redéposée).
     */
    @Transactional
    public RoutingView decide(UUID userId, UUID workspaceId, UUID collectionId, List<Choice> choices) {
        if (choices == null || choices.isEmpty() || choices.size() > MAX_CHOICES) {
            throw new InvalidChoiceException("invalid_choices", "Entre 1 et " + MAX_CHOICES + " choix.");
        }
        Context ctx = context(userId, workspaceId, collectionId);
        Map<UUID, TeamsRoutingProposal> byId = new HashMap<>();
        ctx.rows().forEach(r -> byId.put(r.getId(), r));
        Map<UUID, Workspace> subjects = new HashMap<>();
        ctx.candidates().forEach(w -> subjects.put(w.getId(), w));
        // Tout vérifier avant d'écrire : un choix invalide ne laisse rien à moitié fait.
        for (Choice c : choices) {
            if (c == null || c.proposalId() == null || !byId.containsKey(c.proposalId())) {
                throw new TeamsUiaCollectionNotFoundException(TeamsUiaCollectService.NOT_FOUND);
            }
            if (c.workspaceId() != null && !subjects.containsKey(c.workspaceId())) {
                throw new InvalidChoiceException("invalid_subject", INVALID_SUBJECT);
            }
            TeamsRoutingProposal p = byId.get(c.proposalId());
            if (!sameChoice(p, c)) {
                requireRedecidable(userId, p);
            }
        }
        Map<String, List<TeamsUiaCollectService.PreviewMessage>> byConversation = groups(ctx.collection());
        OffsetDateTime now = OffsetDateTime.now();
        for (Choice c : choices) {
            TeamsRoutingProposal p = byId.get(c.proposalId());
            if (sameChoice(p, c)) {
                continue; // même choix qu'avant : rien à refaire
            }
            String decision = c.workspaceId() == null ? TeamsRoutingProposal.DECISION_UNFILED
                    : p.getDecision() != null || !c.workspaceId().equals(p.getProposedWorkspaceId())
                            ? TeamsRoutingProposal.DECISION_CORRECTED
                            : TeamsRoutingProposal.DECISION_VALIDATED;
            apply(userId, ctx.central(), p, decision, c.workspaceId() == null ? null : subjects.get(c.workspaceId()),
                    byConversation, now);
        }
        proposals.saveAll(ctx.rows());
        return view(collectionId, ctx.rows(), ctx.candidates());
    }

    /**
     * F-300 / SF-300-02 — ventilation directe (mode direct seulement) : chaque proposition non décidée qui désigne un
     * sujet est déposée, décision {@code DIRECTE} ; les autres restent à ranger, sans décision.
     */
    @Transactional
    public RoutingView direct(UUID userId, UUID workspaceId, UUID collectionId) {
        Context ctx = context(userId, workspaceId, collectionId);
        if (!settingsOf(userId, ctx.central().getHostId()).direct()) {
            throw new TeamsUiaException("not_direct", NOT_DIRECT);
        }
        Map<UUID, Workspace> subjects = new HashMap<>();
        ctx.candidates().forEach(w -> subjects.put(w.getId(), w));
        Map<String, List<TeamsUiaCollectService.PreviewMessage>> byConversation = groups(ctx.collection());
        OffsetDateTime now = OffsetDateTime.now();
        for (TeamsRoutingProposal p : ctx.rows()) {
            Workspace target = p.getProposedWorkspaceId() == null ? null : subjects.get(p.getProposedWorkspaceId());
            if (p.getDecision() == null && target != null) {
                apply(userId, ctx.central(), p, TeamsRoutingProposal.DECISION_DIRECT, target, byConversation, now);
            }
        }
        proposals.saveAll(ctx.rows());
        return view(collectionId, ctx.rows(), ctx.candidates());
    }

    /** F-300 / SF-300-02 — le mode de ventilation du poste du terminal (aucune ligne : tout à faux). */
    public SettingsView settings(UUID userId, UUID workspaceId) {
        Workspace central = workspaceService.requireOwned(userId, workspaceId);
        TeamsUiaCollectService.requireCentral(central);
        return settingsOf(userId, central.getHostId());
    }

    /** F-300 / SF-300-02 — règle le mode de ventilation du poste. */
    @Transactional
    public SettingsView updateSettings(UUID userId, UUID workspaceId, boolean direct, boolean autoProcess) {
        Workspace central = workspaceService.requireOwned(userId, workspaceId);
        TeamsUiaCollectService.requireCentral(central);
        TeamsRoutingSettings row = settings.findByHostIdAndUserId(central.getHostId(), userId)
                .orElseGet(() -> TeamsRoutingSettings.builder().hostId(central.getHostId()).userId(userId).build());
        row.setDirect(direct);
        row.setAutoProcess(autoProcess);
        row.setUpdatedAt(OffsetDateTime.now());
        settings.save(row);
        return new SettingsView(direct, autoProcess);
    }

    SettingsView settingsOf(UUID userId, UUID hostId) {
        return settings.findByHostIdAndUserId(hostId, userId)
                .map(r -> new SettingsView(r.isDirect(), r.isAutoProcess())).orElse(new SettingsView(false, false));
    }

    private record Context(Workspace central, TeamsUiaCollection collection, List<Workspace> candidates,
            List<TeamsRoutingProposal> rows) {
    }

    /** Contrôles (terminal du poste, relevé des non lues) et propositions enregistrées, calculées au besoin. */
    private Context context(UUID userId, UUID workspaceId, UUID collectionId) {
        proposals(userId, workspaceId, collectionId);
        Workspace central = workspaceService.requireOwned(userId, workspaceId);
        TeamsUiaCollection row = collections.findByIdAndUserIdAndWorkspaceId(collectionId, userId, workspaceId)
                .orElseThrow(() -> new TeamsUiaCollectionNotFoundException(TeamsUiaCollectService.NOT_FOUND));
        return new Context(central, row, candidates(userId, central.getHostId()),
                new ArrayList<>(proposals.findByUserIdAndCollectionIdOrderByPositionAsc(userId, collectionId)));
    }

    private static boolean sameChoice(TeamsRoutingProposal p, Choice c) {
        return p.getDecision() != null && java.util.Objects.equals(p.getFinalWorkspaceId(), c.workspaceId());
    }

    /** Où attend la carte d'une proposition : son sujet, ou le terminal du poste si elle est « à ranger ». */
    private static UUID cardHome(TeamsRoutingProposal p) {
        return p.getFinalWorkspaceId() != null ? p.getFinalWorkspaceId() : p.getCentralWorkspaceId();
    }

    /** Une décision déjà prise ne se refait que si sa carte attend encore. */
    private void requireRedecidable(UUID userId, TeamsRoutingProposal p) {
        if (p.getDecision() == null || p.getDepositedCollectionId() == null) {
            return;
        }
        boolean open = collections.findByIdAndUserIdAndWorkspaceId(p.getDepositedCollectionId(), userId,
                cardHome(p)).map(TeamsUiaCollection::isOpen).orElse(false);
        if (!open) {
            throw new TeamsUiaException("already_sent", ALREADY_SENT);
        }
    }

    /**
     * Applique une décision : annule la carte précédente si elle attend encore, puis dépose la conversation dans le
     * sujet retenu — ou, « à ranger », dans le terminal du poste lui-même : elle y reste en carte en attente au lieu
     * de se perdre (le relevé l'a marquée lue dans Teams).
     */
    private void apply(UUID userId, Workspace central, TeamsRoutingProposal p, String decision, Workspace target,
            Map<String, List<TeamsUiaCollectService.PreviewMessage>> byConversation, OffsetDateTime now) {
        if (p.getDepositedCollectionId() != null) {
            collectService.cancel(userId, cardHome(p), p.getDepositedCollectionId());
            p.setDepositedCollectionId(null);
        }
        p.setDecision(decision);
        p.setDecidedAt(now);
        p.setFinalWorkspaceId(target == null ? null : target.getId());
        TeamsUiaCollection card = collectService.depositRouted(userId, target == null ? central : target,
                p.getConversationLabel(), byConversation.getOrDefault(p.getConversationLabel(), List.of()));
        p.setDepositedCollectionId(card == null ? null : card.getId());
    }

    /** Les sujets du compte sur ce poste, entre lesquels ventiler : ni terminal du poste, ni Teams, ni Jarvis. */
    List<Workspace> candidates(UUID userId, UUID hostId) {
        return workspaces.findByUserIdAndHostId(userId, hostId).stream()
                .filter(w -> !w.isHostTerminal() && !w.isTeamsTerminal() && !w.isJarvisThread())
                .filter(w -> w.getArchivedAt() == null && w.getMergedIntoId() == null)
                .sorted(Comparator.comparing(w -> w.getName() == null ? "" : w.getName().toLowerCase(Locale.ROOT)))
                .toList();
    }

    private List<TeamsRoutingProposal> compute(UUID userId, Workspace central, TeamsUiaCollection row,
            List<Workspace> candidates) {
        Map<UUID, String> names = new HashMap<>();
        candidates.forEach(w -> names.put(w.getId(), w.getName()));
        List<UUID> ids = candidates.stream().map(Workspace::getId).toList();
        Map<String, List<TeamsUiaCollectService.PreviewMessage>> byConversation = groups(row);
        OffsetDateTime now = OffsetDateTime.now();
        List<TeamsRoutingProposal> out = new ArrayList<>();
        int position = 0;
        for (Map.Entry<String, List<TeamsUiaCollectService.PreviewMessage>> e : byConversation.entrySet()) {
            String label = e.getKey();
            String key = TeamsUiaCollectService.conversationKey(label);
            Proposal p = ids.isEmpty() ? new Proposal(null, TeamsRoutingProposal.SOURCE_NONE,
                    "aucun sujet sur ce poste")
                    : propose(userId, central.getHostId(), key, e.getValue(), ids, names, now);
            out.add(TeamsRoutingProposal.builder().id(UUID.randomUUID()).userId(userId).hostId(central.getHostId())
                    .centralWorkspaceId(central.getId()).collectionId(row.getId()).position(position++)
                    .conversationKey(key).conversationLabel(label).messageCount(e.getValue().size())
                    .proposedWorkspaceId(p.workspaceId()).source(p.source()).evidence(clip(p.evidence(), MAX_EVIDENCE))
                    .createdAt(now).build());
        }
        return out;
    }

    private record Proposal(UUID workspaceId, String source, String evidence) {
    }

    private Proposal propose(UUID userId, UUID hostId, String key, List<TeamsUiaCollectService.PreviewMessage> msgs,
            List<UUID> ids, Map<UUID, String> names, OffsetDateTime now) {
        // (a) la mémoire : la dernière décision du PO, sinon le dernier envoi.
        UUID memory = null;
        String memoryEvidence = null;
        Optional<TeamsRoutingProposal> decided = proposals
                .findFirstByUserIdAndHostIdAndConversationKeyAndDecidedAtIsNotNullAndFinalWorkspaceIdInOrderByDecidedAtDesc(
                        userId, hostId, key, ids);
        if (decided.isPresent()) {
            memory = decided.get().getFinalWorkspaceId();
            memoryEvidence = "rangée dans « " + names.get(memory) + " » le " + DAY.format(decided.get().getDecidedAt());
        } else {
            Optional<TeamsUiaSentMessage> last = sent.findFirstByUserIdAndConversationKeyAndWorkspaceIdInOrderBySentAtDesc(
                    userId, key, ids);
            if (last.isPresent()) {
                memory = last.get().getWorkspaceId();
                memoryEvidence = "envoyée à « " + names.get(memory) + " » le " + DAY.format(last.get().getSentAt());
            }
        }
        // (b) les tickets cités, exclusifs à un sujet.
        Set<String> tickets = tickets(msgs);
        Map<String, UUID> exclusive = new LinkedHashMap<>();
        for (String ticket : tickets) {
            Set<UUID> citing = citing(userId, ids, ticket, now);
            if (citing.size() == 1) {
                exclusive.put(ticket, citing.iterator().next());
            }
        }
        Set<UUID> ticketSubjects = new LinkedHashSet<>(exclusive.values());
        UUID ticketSubject = ticketSubjects.size() == 1 ? ticketSubjects.iterator().next() : null;

        if (memory != null) {
            StringBuilder ev = new StringBuilder(memoryEvidence);
            if (ticketSubject != null && !ticketSubject.equals(memory)) {
                ev.append(" ; mais cite ").append(String.join(", ", exclusive.keySet())).append(", vu dans « ")
                        .append(names.get(ticketSubject)).append(" »");
            } else if (ticketSubject != null) {
                ev.append(" ; cite ").append(String.join(", ", exclusive.keySet()));
            }
            return new Proposal(memory, TeamsRoutingProposal.SOURCE_MEMORY, ev.toString());
        }
        if (ticketSubject != null) {
            return new Proposal(ticketSubject, TeamsRoutingProposal.SOURCE_TICKETS, "cite "
                    + String.join(", ", exclusive.keySet()) + ", vu seulement dans « " + names.get(ticketSubject) + " »");
        }
        String why;
        if (ticketSubjects.size() > 1) {
            TreeSet<String> where = new TreeSet<>();
            ticketSubjects.forEach(id -> where.add(names.get(id)));
            why = "tickets vus dans plusieurs sujets (" + String.join(", ", where) + ")";
        } else if (!tickets.isEmpty()) {
            why = "cite " + String.join(", ", tickets) + ", mais aucun sujet ne les cite seul";
        } else {
            why = "conversation inconnue, aucun ticket cité";
        }
        return new Proposal(null, TeamsRoutingProposal.SOURCE_NONE, why);
    }

    /** Les tickets cités dans la conversation, dans l'ordre, 20 au plus. */
    static Set<String> tickets(List<TeamsUiaCollectService.PreviewMessage> msgs) {
        Set<String> out = new LinkedHashSet<>();
        for (TeamsUiaCollectService.PreviewMessage m : msgs) {
            List<String> sources = new ArrayList<>();
            if (m.text() != null) {
                sources.add(m.text());
            }
            sources.addAll(m.links());
            for (String source : sources) {
                Matcher matcher = TICKET.matcher(source);
                while (matcher.find() && out.size() < MAX_TICKETS) {
                    out.add(matcher.group(1));
                }
            }
        }
        return out;
    }

    /** Les sujets dont le fil cite ce ticket mot pour mot depuis 60 jours. */
    private Set<UUID> citing(UUID userId, List<UUID> ids, String ticket, OffsetDateTime now) {
        Pattern exact = Pattern.compile("(?<![A-Za-z0-9])" + Pattern.quote(ticket) + "(?![0-9])");
        Set<UUID> out = new LinkedHashSet<>();
        for (Object[] hit : messages.findCiting(userId, ids, now.minusDays(TICKET_WINDOW_DAYS), "%" + ticket + "%",
                PageRequest.of(0, MAX_CITING_MESSAGES))) {
            if (hit[1] instanceof String content && exact.matcher(content).find()) {
                out.add((UUID) hit[0]);
            }
        }
        return out;
    }

    /** Les messages du relevé par conversation (libellé coupé comme la proposition), dans l'ordre. */
    private Map<String, List<TeamsUiaCollectService.PreviewMessage>> groups(TeamsUiaCollection row) {
        Map<String, List<TeamsUiaCollectService.PreviewMessage>> byConversation = new LinkedHashMap<>();
        for (TeamsUiaCollectService.PreviewMessage m : read(row)) {
            String label = m.conversation() == null || m.conversation().isBlank() ? row.getTitle() : m.conversation();
            byConversation.computeIfAbsent(clip(label, 500), k -> new ArrayList<>()).add(m);
        }
        return byConversation;
    }

    private List<TeamsUiaCollectService.PreviewMessage> read(TeamsUiaCollection row) {
        try {
            return objectMapper.readValue(row.getMessagesJson(),
                    new TypeReference<List<TeamsUiaCollectService.PreviewMessage>>() { });
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Collecte Teams illisible", e);
        }
    }

    private static RoutingView view(UUID collectionId, List<TeamsRoutingProposal> rows, List<Workspace> candidates) {
        Map<UUID, String> names = new HashMap<>();
        candidates.forEach(w -> names.put(w.getId(), w.getName()));
        List<ProposalView> views = rows.stream().map(r -> new ProposalView(r.getId(), r.getConversationLabel(),
                r.getMessageCount(), ref(r.getProposedWorkspaceId(), names), r.getSource(), r.getEvidence(),
                r.getDecision(), ref(r.getFinalWorkspaceId(), names), r.getDepositedCollectionId() != null)).toList();
        return new RoutingView(collectionId, views,
                candidates.stream().map(w -> new SubjectRef(w.getId(), w.getName())).toList());
    }

    /** Un sujet disparu depuis (archivé, fusionné) n'est plus montré comme destination. */
    private static SubjectRef ref(UUID id, Map<UUID, String> names) {
        return id == null || !names.containsKey(id) ? null : new SubjectRef(id, names.get(id));
    }

    private static String clip(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
