package fr.claudegateway.atelier.journey;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import fr.claudegateway.atelier.WorkspaceService;

/**
 * <b>Le parcours du sujet d'un terminal</b> (F-176) : lire son mode et sa phase, changer de mode.
 *
 * <p><b>Isolation.</b> Chaque méthode publique appelle {@code requireOwned} <b>en premier</b> — un
 * terminal d'autrui rend 404 avant que quoi que ce soit d'autre ne soit lu. Les lectures portent
 * ensuite {@code user_id} <i>et</i> {@code workspace_id}.</p>
 *
 * <p><b>Pas de ligne = Libre</b> (décision Q4) : la lecture n'écrit jamais ; seule une décision
 * (changer de mode…) crée la ligne.</p>
 */
@Service
public class SubjectJourneyService {

    private static final Logger log = LoggerFactory.getLogger(SubjectJourneyService.class);

    private final SubjectJourneyRepository repository;
    private final SubjectJourneyEventRepository events;
    private final WorkspaceService workspaceService;
    private final Clock clock;

    public SubjectJourneyService(SubjectJourneyRepository repository,
                                 SubjectJourneyEventRepository events,
                                 WorkspaceService workspaceService,
                                 Clock clock) {
        this.repository = repository;
        this.events = events;
        this.workspaceService = workspaceService;
        this.clock = clock;
    }

    /** Le parcours du terminal ; Libre s'il n'a jamais été décidé. 404 sur un terminal d'autrui. */
    @Transactional(readOnly = true)
    public SubjectJourney get(UUID userId, UUID workspaceId) {
        workspaceService.requireOwned(userId, workspaceId); // 404 — TOUJOURS en premier
        return withOpenChantiers(find(userId, workspaceId).orElseGet(() -> blank(userId, workspaceId)));
    }

    /**
     * Le parcours tel que le tour le lit — <b>sans</b> repasser par {@code requireOwned} : l'appelant
     * (la boucle de l'agent) a déjà le terminal possédé du tour. Libre si rien n'est décidé.
     */
    @Transactional(readOnly = true)
    public SubjectJourney forTurn(UUID userId, UUID workspaceId) {
        return withOpenChantiers(find(userId, workspaceId).orElseGet(() -> blank(userId, workspaceId)));
    }

    /**
     * Le parcours <b>vu du fil</b> du chantier {@code chantier} (F-221 / SF-221-01) : le chantier N au focus,
     * les autres chantiers ouverts — focus réel compris — résumés. Rien n'est écrit : le focus persisté ne
     * bouge pas (un volet de droite ne vole jamais le focus du volet de gauche). {@code null}, le focus, ou
     * un chantier qui n'est plus ouvert ⇒ le parcours du tour ordinaire ({@link #forTurn}).
     */
    public SubjectJourney forLane(UUID userId, UUID workspaceId, Integer chantier) {
        SubjectJourney journey = forTurn(userId, workspaceId);
        if (chantier == null || journey == null || journey.getCreatedAt() == null
                || chantier == journey.getChantierNumber()) {
            return journey;
        }
        SubjectJourneyChantier row = openRow(journey, chantier);
        if (row == null) {
            return journey;
        }
        SubjectJourney view = SubjectJourney.builder()
                .workspaceId(journey.getWorkspaceId())
                .userId(journey.getUserId())
                .mode(journey.getMode())
                .createdAt(journey.getCreatedAt())
                .updatedAt(journey.getUpdatedAt())
                .build();
        copyInto(row, view);
        java.util.List<SubjectJourneyChantier> others = new java.util.ArrayList<>();
        if (chantiers != null) {
            for (SubjectJourneyChantier other : chantiers.findByUserIdAndWorkspaceIdAndStatusOrderByNumberAsc(
                    userId, workspaceId, SubjectJourneyChantier.OPEN)) {
                if (other.getNumber() != chantier) {
                    others.add(other);
                }
            }
        }
        view.setOtherOpenChantiers(java.util.List.copyOf(others));
        return view;
    }

    /**
     * L'ouverture du chantier {@code number} (F-221 / SF-221-01), ouvert ou clos : la frontière du passé
     * commun que relit son fil. Vide si le chantier est inconnu.
     */
    /** Le worktree du chantier {@code number} (F-221 / SF-221-06), s'il en a un : {@code [chemin, branche]}. */
    public java.util.Optional<String[]> chantierWorktree(UUID userId, UUID workspaceId, int number) {
        if (chantiers == null) {
            return java.util.Optional.empty();
        }
        return chantiers.findFirstByUserIdAndWorkspaceIdAndNumber(userId, workspaceId, number)
                .filter(row -> row.getWorktreePath() != null && !row.getWorktreePath().isBlank())
                .map(row -> new String[] {row.getWorktreePath(), row.getWorktreeBranch()});
    }

    /**
     * Enregistre le worktree du chantier {@code number} (F-221 / SF-221-06) — sur SA ligne, filtrée
     * {@code user_id} + {@code workspace_id}. Sans ligne (chantier inconnu) : rien.
     */
    @Transactional
    public void recordChantierWorktree(UUID userId, UUID workspaceId, int number, String path, String branch) {
        if (chantiers == null) {
            return;
        }
        chantiers.findFirstByUserIdAndWorkspaceIdAndNumber(userId, workspaceId, number).ifPresent(row -> {
            row.setWorktreePath(path);
            row.setWorktreeBranch(branch);
            chantiers.save(row);
        });
    }

    public java.util.Optional<java.time.OffsetDateTime> chantierOpenedAt(UUID userId, UUID workspaceId,
            int number) {
        if (chantiers == null) {
            return java.util.Optional.empty();
        }
        return chantiers.findFirstByUserIdAndWorkspaceIdAndNumber(userId, workspaceId, number)
                .map(SubjectJourneyChantier::getOpenedAt);
    }

    /**
     * <b>Change le mode du sujet</b> (SF-176-01) — le geste du menu du terminal.
     *
     * <p>Passer en Guidé ouvre le parcours en <b>Investigation</b> si le sujet n'a jamais été guidé, ou
     * s'il avait été clos ; sinon il reprend la phase où il était (repasser par Libre ne perd rien).
     * Repasser en Libre garde la phase et le plan — la porte cesse simplement de s'appliquer (Q4).</p>
     *
     * @throws InvalidJourneyException mode absent ou inconnu
     */
    @Transactional
    public SubjectJourney setMode(UUID userId, UUID workspaceId, String rawMode) {
        return setMode(userId, workspaceId, rawMode, null);
    }

    /**
     * Même geste, avec le <b>titre</b> du chantier qui s'ouvre (SF-176-11) — ignoré si le passage en
     * Guidé reprend un chantier en cours.
     */
    @Transactional
    public SubjectJourney setMode(UUID userId, UUID workspaceId, String rawMode, String title) {
        workspaceService.requireOwned(userId, workspaceId); // 404 — TOUJOURS en premier
        JourneyMode mode = JourneyMode.parse(rawMode);
        if (mode == null) {
            throw new InvalidJourneyException("Le mode est « LIBRE » ou « GUIDE ».");
        }
        SubjectJourney journey = find(userId, workspaceId).orElseGet(() -> blank(userId, workspaceId));
        boolean reopen = mode == JourneyMode.GUIDE && journey.getPhase() == JourneyPhase.CLOS;
        if (journey.getMode() == mode && journey.getCreatedAt() != null && !reopen) {
            return journey; // rien ne change : pas d'écriture, pas d'événement
        }
        SubjectJourney saved = applyMode(journey, mode, OffsetDateTime.now(clock), title);
        record(saved, SubjectJourneyEvent.MODE_CHANGED, "USER");
        return saved;
    }

    /**
     * <b>[Passer en guidé]</b> (SF-176-02) : la proposition de l'agent est acceptée — le sujet passe en
     * Guidé (Investigation) et la carte disparaît. Sans proposition en attente : même effet que le menu.
     */
    @Transactional
    public SubjectJourney acceptGuidedProposal(UUID userId, UUID workspaceId) {
        workspaceService.requireOwned(userId, workspaceId); // 404 — TOUJOURS en premier
        SubjectJourney journey = find(userId, workspaceId).orElseGet(() -> blank(userId, workspaceId));
        // SF-176-11 : la raison de la proposition titre le chantier qui s'ouvre.
        String title = journey.getGuidedProposalReason();
        OffsetDateTime now = OffsetDateTime.now(clock);
        SubjectJourney saved;
        if (journey.isGuided() && journey.hasOpenFocus()) {
            // F-206 : déjà guidé — la proposition ouvre un chantier DE PLUS, sans clore les autres.
            journey.setGuidedProposedAt(null);
            journey.setGuidedProposalReason(null);
            openChantier(journey, title, now);
            saved = save(journey, now);
        } else {
            saved = applyMode(journey, JourneyMode.GUIDE, now, title);
        }
        record(saved, SubjectJourneyEvent.GUIDED_ACCEPTED, null);
        return withOpenChantiers(saved);
    }

    /**
     * <b>[Rester libre]</b> (SF-176-02) : la proposition est écartée, et l'agent ne la refera plus sur ce
     * sujet. Le mode ne change pas.
     */
    @Transactional
    public SubjectJourney declineGuidedProposal(UUID userId, UUID workspaceId) {
        workspaceService.requireOwned(userId, workspaceId); // 404 — TOUJOURS en premier
        SubjectJourney journey = find(userId, workspaceId).orElseGet(() -> blank(userId, workspaceId));
        OffsetDateTime now = OffsetDateTime.now(clock);
        journey.setGuidedProposedAt(null);
        journey.setGuidedProposalReason(null);
        if (!journey.isGuided()) {
            // F-206 : écarter un chantier DE PLUS (sujet déjà guidé) ne ferme pas la porte aux suivants.
            journey.setGuidedDeclinedAt(now);
        }
        SubjectJourney saved = save(journey, now);
        record(saved, SubjectJourneyEvent.GUIDED_DECLINED, null);
        return saved;
    }

    /** Ce que l'agent apprend en proposant le mode guidé (SF-176-02). */
    public enum ProposalOutcome {
        /** La carte est posée. */
        PROPOSED,
        /** La même proposition attend déjà le choix de l'utilisateur. */
        ALREADY_PROPOSED,
        /** Le sujet est déjà guidé. */
        ALREADY_GUIDED,
        /** L'utilisateur a choisi de rester libre sur ce sujet. */
        DECLINED,
        /** Sujet déjà guidé : la carte propose un chantier DE PLUS, sans clore les autres (F-206). */
        PROPOSED_NEW_CHANTIER
    }

    /**
     * <b>L'agent propose le mode guidé</b> (SF-176-02). Le terminal est celui <b>du tour</b>, déjà
     * possédé ; la lecture filtre quand même {@code user_id}. Titrée par la clé du ticket qu'elle traite (F-271 /
     * SF-271-01, D3 — clé illisible ignorée) ; le {@code motif} ({@code LONG} ou {@code RISQUE}, vérifié par
     * l'appelant — F-295 / SF-295-01) est journalisé dans {@link SubjectJourneyEvent#GUIDED_PROPOSED}.
     *
     * @throws InvalidJourneyException raison vide
     */
    @Transactional
    public ProposalOutcome proposeGuided(UUID userId, UUID workspaceId, String reason, String ticket, String motif) {
        String clean = reason == null ? "" : reason.strip();
        return propose(userId, workspaceId, clean.isEmpty() ? clean : ChantierTicket.title(ticket, clean), motif);
    }

    private ProposalOutcome propose(UUID userId, UUID workspaceId, String reason, String motif) {
        String cleanReason = reason == null ? "" : reason.strip();
        if (cleanReason.isEmpty()) {
            throw new InvalidJourneyException("reason est requise : pourquoi ce sujet est un chantier.");
        }
        if (cleanReason.length() > MAX_REASON) {
            cleanReason = cleanReason.substring(0, MAX_REASON);
        }
        SubjectJourney journey = find(userId, workspaceId).orElseGet(() -> blank(userId, workspaceId));
        if (journey.isGuided()) {
            if (!journey.hasOpenFocus()) {
                return ProposalOutcome.ALREADY_GUIDED;
            }
            // F-206 : un chantier distinct sur un sujet guidé — proposé, jamais ouvert sans le geste.
            if (journey.getGuidedProposedAt() != null) {
                return ProposalOutcome.ALREADY_PROPOSED;
            }
            OffsetDateTime now = OffsetDateTime.now(clock);
            journey.setGuidedProposedAt(now);
            journey.setGuidedProposalReason(cleanReason);
            SubjectJourney saved = save(journey, now);
            record(saved, SubjectJourneyEvent.GUIDED_PROPOSED, "chantier de plus · motif " + motif);
            return ProposalOutcome.PROPOSED_NEW_CHANTIER;
        }
        if (journey.getGuidedDeclinedAt() != null) {
            return ProposalOutcome.DECLINED;
        }
        if (journey.getGuidedProposedAt() != null) {
            return ProposalOutcome.ALREADY_PROPOSED;
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        journey.setGuidedProposedAt(now);
        journey.setGuidedProposalReason(cleanReason);
        SubjectJourney saved = save(journey, now);
        record(saved, SubjectJourneyEvent.GUIDED_PROPOSED, "motif " + motif);
        return ProposalOutcome.PROPOSED;
    }

    /** Ce qu'une ouverture demandée par l'utilisateur a produit (F-271 / SF-271-01). */
    public record OpenOnWords(boolean opened, int number, String title) {
    }

    /**
     * <b>Ouvre un chantier sur la demande explicite de l'utilisateur</b> (F-271 / SF-271-01, D2) — « prends LDIC-325 et
     * pose-moi le plan » vaut le clic [Passer en guidé] (sujet en Libre) ou [Ouvrir le chantier] (sujet guidé). La
     * citation a été vérifiée par l'appelant. Un chantier ouvert du sujet qui porte déjà la clé n'est pas doublé : il est
     * rendu tel quel. Un « Rester libre » antérieur ne bloque pas une demande explicite. Terminal déjà possédé (le tour) ;
     * la lecture filtre quand même {@code user_id}.
     *
     * @throws InvalidJourneyException raison vide
     */
    @Transactional
    public OpenOnWords openOnUserWords(UUID userId, UUID workspaceId, String reason, String ticket, String channel) {
        String cleanReason = reason == null ? "" : reason.strip();
        if (cleanReason.isEmpty()) {
            throw new InvalidJourneyException("reason est requise : pourquoi ce sujet est un chantier.");
        }
        if (cleanReason.length() > MAX_REASON) {
            cleanReason = cleanReason.substring(0, MAX_REASON);
        }
        String title = ChantierTicket.title(ticket, cleanReason);
        SubjectJourney journey = find(userId, workspaceId).orElseGet(() -> blank(userId, workspaceId));
        String key = ChantierTicket.normalized(ticket);
        if (key != null && journey.isGuided() && journey.hasOpenFocus()) {
            if (ChantierTicket.carries(journey.getChantierTitle(), key)) {
                return new OpenOnWords(false, journey.getChantierNumber(), journey.getChantierTitle());
            }
            for (SubjectJourneyChantier row : openRows(journey)) {
                if (ChantierTicket.carries(row.getTitle(), key)) {
                    return new OpenOnWords(false, row.getNumber(), row.getTitle());
                }
            }
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        SubjectJourney saved;
        if (journey.isGuided() && journey.hasOpenFocus()) {
            journey.setGuidedProposedAt(null);
            journey.setGuidedProposalReason(null);
            openChantier(journey, title, now);
            saved = save(journey, now);
        } else {
            journey.setGuidedDeclinedAt(null); // la demande explicite l'emporte sur un « Rester libre » passé
            saved = applyMode(journey, JourneyMode.GUIDE, now, title);
        }
        record(saved, SubjectJourneyEvent.GUIDED_ACCEPTED, "chantier " + saved.getChantierNumber() + " · "
                + (channel == null || channel.isBlank() ? CHANNEL_CLICK : channel));
        return new OpenOnWords(true, saved.getChantierNumber(), saved.getChantierTitle());
    }

    /** Un chantier ouvert du compte qui porte une clé de ticket (F-271 / SF-271-01). */
    public record TicketChantier(UUID workspaceId, int number, String title) {
    }

    /**
     * <b>« LDIC-325 » → (sujet, chantier)</b> (F-271 / SF-271-01, D3) : les chantiers <b>ouverts</b> du compte dont le titre
     * porte la clé — le chantier au focus de chaque sujet guidé et ceux ouverts à côté. Tout est lu sous {@code user_id}.
     * Best-effort : une panne rend une liste vide.
     */
    @Transactional(readOnly = true)
    public java.util.List<TicketChantier> openChantiersWithTicket(UUID userId, String ticket) {
        String key = ChantierTicket.normalized(ticket);
        if (userId == null || key == null) {
            return java.util.List.of();
        }
        try {
            java.util.Map<String, TicketChantier> found = new java.util.LinkedHashMap<>();
            java.util.Set<String> focuses = new java.util.HashSet<>(); // le focus fait foi sur sa ligne miroir
            for (SubjectJourney j : repository.findByUserIdAndMode(userId, JourneyMode.GUIDE)) {
                focuses.add(j.getWorkspaceId() + "/" + j.getChantierNumber());
                if (j.hasOpenFocus() && ChantierTicket.carries(j.getChantierTitle(), key)) {
                    found.put(j.getWorkspaceId() + "/" + j.getChantierNumber(),
                            new TicketChantier(j.getWorkspaceId(), j.getChantierNumber(), j.getChantierTitle()));
                }
            }
            if (chantiers != null) {
                for (SubjectJourneyChantier row : chantiers.findByUserIdAndStatus(userId, SubjectJourneyChantier.OPEN)) {
                    if (!focuses.contains(row.getWorkspaceId() + "/" + row.getNumber())
                            && ChantierTicket.carries(row.getTitle(), key)) {
                        found.putIfAbsent(row.getWorkspaceId() + "/" + row.getNumber(),
                                new TicketChantier(row.getWorkspaceId(), row.getNumber(), row.getTitle()));
                    }
                }
            }
            return java.util.List.copyOf(found.values());
        } catch (RuntimeException e) {
            log.debug("Chantiers par clé illisibles ({})", e.getClass().getSimpleName());
            return java.util.List.of();
        }
    }

    /**
     * Journalise un départ en autonome programmé par l'outil (F-271 / SF-271-03) : chantier, mode, canal. Terminal du
     * tour, déjà possédé. Best-effort.
     */
    @Transactional
    public void recordAutonomyRequested(UUID userId, UUID workspaceId, int chantier, String mode, String channel) {
        find(userId, workspaceId).ifPresent(journey -> record(journey, SubjectJourneyEvent.AUTONOMY_REQUESTED,
                "chantier " + chantier + " · " + mode + " · " + (channel == null || channel.isBlank() ? "outil"
                        : channel)));
    }

    /**
     * Journalise un refus de la porte (SF-176-04) : la classe et l'outil, jamais la commande.
     * Best-effort.
     */
    @Transactional
    public void recordGateBlocked(SubjectJourney journey, JourneyPlan.Risk risk, String tool) {
        if (journey == null) {
            return;
        }
        record(journey, SubjectJourneyEvent.GATE_BLOCKED, (risk == null ? "?" : risk.name()) + " · " + tool);
    }

    /**
     * Ce que le couloir hors chantier a journalisé (F-274 / SF-274-01) : les chantiers ouverts rattachés, ceux qui
     * ont été ignorés (inconnus ou clos), et si le sujet était en Guidé actif.
     */
    public record OutOfPlanRecord(boolean guided, java.util.List<Integer> attached, java.util.List<Integer> ignored) {
    }

    /**
     * <b>Le couloir hors chantier</b> (F-274 / SF-274-01) : journalise un geste demandé par écrit qui n'appartient au
     * plan d'aucun chantier, ou à plusieurs — un événement {@code OUT_OF_PLAN} par chantier ouvert cité, sinon un seul
     * « aucun chantier ». Rien n'est écrit si le sujet n'est pas en Guidé actif. Lecture déjà possédée (le tour).
     */
    @Transactional
    public OutOfPlanRecord recordOutOfPlan(UUID userId, UUID workspaceId, java.util.List<Integer> cited, String objet,
            String channel) {
        SubjectJourney journey = forTurn(userId, workspaceId);
        if (journey == null || !journey.isGuided()
                || (!journey.hasOpenFocus() && journey.getOtherOpenChantiers().isEmpty())) {
            return new OutOfPlanRecord(false, java.util.List.of(), java.util.List.of());
        }
        java.util.Set<Integer> open = new java.util.TreeSet<>();
        if (journey.hasOpenFocus()) {
            open.add(journey.getChantierNumber());
        }
        for (SubjectJourneyChantier other : journey.getOtherOpenChantiers()) {
            open.add(other.getNumber());
        }
        java.util.List<Integer> attached = new java.util.ArrayList<>();
        java.util.List<Integer> ignored = new java.util.ArrayList<>();
        for (Integer n : cited == null ? java.util.List.<Integer>of() : new java.util.TreeSet<>(cited)) {
            (open.contains(n) ? attached : ignored).add(n);
        }
        String tail = " · " + objet + " · " + channel;
        if (attached.isEmpty()) {
            record(journey, SubjectJourneyEvent.OUT_OF_PLAN, "aucun chantier" + tail);
        } else {
            for (Integer n : attached) {
                record(journey, SubjectJourneyEvent.OUT_OF_PLAN, "chantier " + n + tail);
            }
        }
        return new OutOfPlanRecord(true, java.util.List.copyOf(attached), java.util.List.copyOf(ignored));
    }

    /** Fenêtre des gestes hors plan relus par les chantiers (F-274 / SF-274-02), en jours. */
    public static final int OUT_OF_PLAN_DAYS = 14;

    /** Gestes hors plan gardés par chantier, au plus (F-274 / SF-274-02). */
    public static final int MAX_OUT_OF_PLAN = 5;

    /** Un geste hors plan rattaché à un chantier, tel que l'écran et le tour le relisent (F-274 / SF-274-02). */
    public record OutOfPlanGesture(OffsetDateTime at, String objet) {
    }

    /**
     * <b>Rattaché à chacun</b> (F-274 / SF-274-02) : les gestes hors plan des {@link #OUT_OF_PLAN_DAYS} derniers jours,
     * rangés par chantier (clé 0 = « aucun chantier »), les plus récents d'abord, {@link #MAX_OUT_OF_PLAN} au plus par
     * clé. Filtré par utilisateur ET sujet. Best-effort : un journal illisible rend une carte vide.
     */
    @Transactional(readOnly = true)
    public java.util.Map<Integer, java.util.List<OutOfPlanGesture>> outOfPlanByChantier(UUID userId,
            UUID workspaceId) {
        java.util.Map<Integer, java.util.List<OutOfPlanGesture>> byChantier = new java.util.TreeMap<>();
        if (events == null || userId == null || workspaceId == null) {
            return byChantier;
        }
        try {
            for (SubjectJourneyEvent e : events
                    .findTop50ByUserIdAndWorkspaceIdAndTypeAndCreatedAtAfterOrderByCreatedAtDesc(userId, workspaceId,
                            SubjectJourneyEvent.OUT_OF_PLAN, OffsetDateTime.now(clock).minusDays(OUT_OF_PLAN_DAYS))) {
                OutOfPlanParsed parsed = OutOfPlanParsed.of(e.getDetail());
                if (parsed == null) {
                    continue;
                }
                java.util.List<OutOfPlanGesture> list =
                        byChantier.computeIfAbsent(parsed.chantier(), k -> new java.util.ArrayList<>());
                if (list.size() < MAX_OUT_OF_PLAN) {
                    list.add(new OutOfPlanGesture(e.getCreatedAt(), parsed.objet()));
                }
            }
        } catch (RuntimeException ex) {
            log.debug("Gestes hors plan illisibles (best-effort) : {}", ex.getMessage());
            return new java.util.TreeMap<>();
        }
        byChantier.replaceAll((k, v) -> java.util.List.copyOf(v));
        return byChantier;
    }

    /** Le {@code detail} d'un événement {@code OUT_OF_PLAN} lu : le chantier (0 = aucun) et l'objet. */
    record OutOfPlanParsed(int chantier, String objet) {
        static OutOfPlanParsed of(String detail) {
            if (detail == null) {
                return null;
            }
            int chantier;
            String rest;
            if (detail.startsWith("aucun chantier · ")) {
                chantier = 0;
                rest = detail.substring("aucun chantier · ".length());
            } else if (detail.startsWith("chantier ")) {
                int dot = detail.indexOf(" · ");
                if (dot < 0) {
                    return null;
                }
                try {
                    chantier = Integer.parseInt(detail.substring("chantier ".length(), dot).strip());
                } catch (NumberFormatException ex) {
                    return null;
                }
                rest = detail.substring(dot + 3);
            } else {
                return null;
            }
            int channel = rest.lastIndexOf(" · écrit « ");
            String objet = (channel >= 0 ? rest.substring(0, channel) : rest).strip();
            return objet.isEmpty() || chantier < 0 ? null : new OutOfPlanParsed(chantier, objet);
        }
    }

    /** Ce que l'agent apprend en posant son plan (SF-176-03). */
    public enum PlanOutcome {
        /** Le plan est posé, il attend la validation de l'utilisateur. */
        SET,
        /** Un plan déjà validé a été modifié et l'objectif change : c'est un amendement, à revalider. */
        AMENDMENT,
        /** Amendement dans le même objectif (F-222 / SF-222-01) : appliqué sans clic, le plan reste validé. */
        AMENDMENT_APPLIED,
        /**
         * Amendement annoncé dans l'objectif, mais qui ajoute ou modifie une étape EXTERNE (F-222 / SF-222-04) : jamais
         * appliqué sans clic, il est à revalider comme un amendement.
         */
        AMENDMENT_EXTERNAL,
        /** Le sujet est en Libre : le plan structuré est celui du mode guidé. */
        NOT_GUIDED,
        /** Le sujet est clos. */
        CLOSED,
        /** Aucune étape lisible. */
        EMPTY,
        /** Le sujet est en Investigation : diagnostic d'abord, confirmé par l'utilisateur (SF-176-05). */
        NEEDS_DIAGNOSIS
    }

    // ------------------------------------------------------------------ SF-176-05 : les transitions

    /** Ce que l'agent apprend en posant son diagnostic. */
    public enum DiagnosisOutcome { PROPOSED, NOT_INVESTIGATING, NOT_GUIDED }

    /**
     * <b>L'agent pose son diagnostic</b> (SF-176-05) : ce qu'il a compris, ses preuves, son niveau de
     * confiance. L'utilisateur voit « Prêt à planifier » [Planifier] [Continuer l'investigation].
     *
     * @throws InvalidJourneyException diagnostic ou preuves vides
     */
    @Transactional
    public DiagnosisOutcome submitDiagnosis(UUID userId, UUID workspaceId, String diagnosis, String evidence,
            String confidence) {
        return submitDiagnosis(userId, workspaceId, null, diagnosis, evidence, confidence);
    }

    /** Même geste, sur le chantier ouvert {@code chantier} ({@code null} = le focus) — F-206. */
    @Transactional
    public DiagnosisOutcome submitDiagnosis(UUID userId, UUID workspaceId, Integer chantier, String diagnosis,
            String evidence, String confidence) {
        SubjectJourney journey = target(userId, workspaceId, chantier);
        if (!journey.isGuided()) {
            return DiagnosisOutcome.NOT_GUIDED;
        }
        if (journey.getPhase() != JourneyPhase.INVESTIGATION) {
            return DiagnosisOutcome.NOT_INVESTIGATING;
        }
        String cleanDiagnosis = JourneyPlan.bound(diagnosis, MAX_DIAGNOSIS);
        String cleanEvidence = JourneyPlan.bound(evidence, MAX_DIAGNOSIS);
        if (cleanDiagnosis == null || cleanEvidence == null) {
            throw new InvalidJourneyException("Le diagnostic et ses preuves sont requis : ce que tu as compris, "
                    + "et ce qui le montre.");
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        journey.setDiagnosis(cleanDiagnosis);
        journey.setDiagnosisEvidence(cleanEvidence);
        journey.setDiagnosisConfidence(confidenceOf(confidence));
        journey.setDiagnosisProposedAt(now);
        SubjectJourney saved = save(journey, now);
        record(saved, SubjectJourneyEvent.DIAGNOSIS_PROPOSED, saved.getDiagnosisConfidence());
        return DiagnosisOutcome.PROPOSED;
    }

    /** [Planifier] : le diagnostic est accepté, le sujet passe en Plan (SF-176-05). */
    @Transactional
    public SubjectJourney confirmDiagnosis(UUID userId, UUID workspaceId) {
        return confirmDiagnosis(userId, workspaceId, null);
    }

    /** [Planifier] sur le chantier ouvert {@code chantier} ({@code null} = le focus) — F-206. Rend le focus. */
    @Transactional
    public SubjectJourney confirmDiagnosis(UUID userId, UUID workspaceId, Integer chantier) {
        workspaceService.requireOwned(userId, workspaceId); // 404 — TOUJOURS en premier
        SubjectJourney journey = requireGuided(userId, workspaceId, chantier);
        if (journey.getPhase() != JourneyPhase.INVESTIGATION || journey.getDiagnosisProposedAt() == null) {
            throw new InvalidJourneyException("Aucun diagnostic n'attend de confirmation.");
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        journey.setDiagnosisProposedAt(null);
        moveTo(journey, JourneyPhase.PLAN, now);
        SubjectJourney saved = save(journey, now);
        record(saved, SubjectJourneyEvent.DIAGNOSIS_CONFIRMED, saved.getDiagnosisConfidence());
        return focusAfter(saved, userId, workspaceId);
    }

    /** [Continuer l'investigation] : le diagnostic reste lisible, le sujet reste en Investigation. */
    @Transactional
    public SubjectJourney dismissDiagnosis(UUID userId, UUID workspaceId) {
        return dismissDiagnosis(userId, workspaceId, null);
    }

    /** [Continuer l'investigation] sur le chantier {@code chantier} ({@code null} = le focus) — F-206. */
    @Transactional
    public SubjectJourney dismissDiagnosis(UUID userId, UUID workspaceId, Integer chantier) {
        workspaceService.requireOwned(userId, workspaceId); // 404 — TOUJOURS en premier
        SubjectJourney journey = requireGuided(userId, workspaceId, chantier);
        OffsetDateTime now = OffsetDateTime.now(clock);
        journey.setDiagnosisProposedAt(null);
        SubjectJourney saved = save(journey, now);
        record(saved, SubjectJourneyEvent.DIAGNOSIS_DISMISSED, null);
        return focusAfter(saved, userId, workspaceId);
    }

    /** Ce que l'agent apprend en faisant avancer une étape. */
    public enum StepOutcome { UPDATED, TO_VERIFICATION, ALL_VERIFIED, FAILED, NOT_EXECUTING, NO_SUCH_STEP,
        NOT_GUIDED, BLOCKED, UNBLOCKED, ACTOR_SET }

    /** Le résultat d'une étape avancée : l'issue et le plan à jour. */
    public record StepChange(StepOutcome outcome, JourneyPlan plan) {
    }

    /**
     * <b>L'agent fait avancer une étape</b> (SF-176-05) : {@code FAIT} après l'avoir exécutée,
     * {@code VERIFIE} ou {@code ECHEC} après l'avoir vérifiée comme le plan le dit — preuves à l'appui.
     *
     * <p>Quand plus aucune étape n'est « à faire », le sujet passe en <b>Vérification</b> (les étapes qui
     * attendent un input le gardent en Exécution). Quand toutes sont vérifiées, la clôture est
     * <b>proposée</b> à l'utilisateur.</p>
     *
     * @param stepNumber le rang de l'étape, à partir de 1
     * @throws InvalidJourneyException état inconnu, ou vérification sans preuve
     */
    @Transactional
    public StepChange updateStep(UUID userId, UUID workspaceId, int stepNumber, String rawStatus,
            String evidence) {
        return updateStep(userId, workspaceId, null, stepNumber, rawStatus, evidence);
    }

    /** Même geste, sur le chantier ouvert {@code chantier} ({@code null} = le focus) — F-206. */
    @Transactional
    public StepChange updateStep(UUID userId, UUID workspaceId, Integer chantier, int stepNumber, String rawStatus,
            String evidence) {
        return updateStep(userId, workspaceId, chantier, stepNumber, rawStatus, evidence, null);
    }

    /**
     * Même geste, avec <b>qui exécute l'étape</b> (F-219 / SF-219-06). {@code rawActor} seul (sans état)
     * requalifie l'étape : permis dès qu'un plan existe, ce n'est <b>pas un amendement</b> (plan courant et plan
     * validé réécrits ensemble), l'état et la phase ne bougent pas.
     *
     * @param rawActor {@code OUTIL}, {@code MOI}, {@code TIERS}, ou vide (inchangé)
     * @throws InvalidJourneyException acteur inconnu, ou ni état ni acteur
     */
    @Transactional
    public StepChange updateStep(UUID userId, UUID workspaceId, Integer chantier, int stepNumber, String rawStatus,
            String evidence, String rawActor) {
        SubjectJourney journey = target(userId, workspaceId, chantier);
        JourneyPlan plan = JourneyPlan.fromJson(journey.getPlanJson());
        if (!journey.isGuided()) {
            return new StepChange(StepOutcome.NOT_GUIDED, plan);
        }
        JourneyPlan.Actor actor = JourneyPlan.Actor.parse(rawActor);
        boolean statusGiven = rawStatus != null && !rawStatus.isBlank();
        if (!statusGiven && actor == null) {
            throw new InvalidJourneyException("status ou actor est requis.");
        }
        boolean validatedCurrent = journey.getValidatedVersion() != null
                && journey.getValidatedVersion() == journey.getPlanVersion();
        if (!statusGiven) {
            return setActor(journey, plan, stepNumber, actor, validatedCurrent);
        }
        if (!validatedCurrent || (journey.getPhase() != JourneyPhase.EXECUTION
                && journey.getPhase() != JourneyPhase.VERIFICATION)) {
            return new StepChange(StepOutcome.NOT_EXECUTING, plan);
        }
        if (stepNumber < 1 || stepNumber > plan.steps().size()) {
            return new StepChange(StepOutcome.NO_SUCH_STEP, plan);
        }
        if (actor != null) {
            plan = plan.withActor(stepNumber - 1, actor);
        }
        JourneyPlan.StepStatus status = parseStepStatus(rawStatus);
        String cleanEvidence = JourneyPlan.bound(evidence, JourneyPlan.MAX_EVIDENCE);
        if (status == JourneyPlan.StepStatus.BLOQUE && cleanEvidence == null) {
            throw new InvalidJourneyException("Un blocage se justifie : evidence est requise (la raison — ce qui "
                    + "manque ou ce qui a échoué sans remède).");
        }
        if ((status == JourneyPlan.StepStatus.VERIFIE || status == JourneyPlan.StepStatus.ECHEC)
                && cleanEvidence == null) {
            throw new InvalidJourneyException("Une vérification se prouve : evidence est requise (ce que tu as "
                    + "observé, la commande et son résultat).");
        }
        JourneyPlan updated = plan.withStep(stepNumber - 1, status, cleanEvidence);
        OffsetDateTime now = OffsetDateTime.now(clock);
        journey.setPlanJson(updated.toJson());
        // Le plan validé suit l'avancement : l'avancement n'est pas un amendement.
        journey.setValidatedPlanJson(updated.toJson());
        StepOutcome outcome = StepOutcome.UPDATED;
        if (status == JourneyPlan.StepStatus.ECHEC) {
            outcome = StepOutcome.FAILED;
        } else if (status == JourneyPlan.StepStatus.BLOQUE) {
            outcome = StepOutcome.BLOCKED; // F-219 : la phase ne bouge pas, l'étape attend qu'on la débloque
        } else if (status == JourneyPlan.StepStatus.A_FAIRE) {
            outcome = StepOutcome.UNBLOCKED;
        } else if (updated.steps().stream().allMatch(s -> s.status() == JourneyPlan.StepStatus.VERIFIE)) {
            if (journey.getPhase() != JourneyPhase.VERIFICATION) {
                moveTo(journey, JourneyPhase.VERIFICATION, now);
            }
            journey.setCloseProposedAt(now);
            outcome = StepOutcome.ALL_VERIFIED;
        } else if (journey.getPhase() == JourneyPhase.EXECUTION && updated.steps().stream()
                .noneMatch(s -> s.status() == JourneyPlan.StepStatus.A_FAIRE
                        || s.status() == JourneyPlan.StepStatus.BLOQUE)) {
            moveTo(journey, JourneyPhase.VERIFICATION, now);
            outcome = StepOutcome.TO_VERIFICATION;
        }
        SubjectJourney saved = save(journey, now);
        record(saved, SubjectJourneyEvent.STEP_UPDATED, stepNumber + " · " + status.name());
        if (outcome == StepOutcome.ALL_VERIFIED) {
            record(saved, SubjectJourneyEvent.CLOSE_PROPOSED, null);
        }
        return new StepChange(outcome, updated);
    }

    /** SF-219-06 : requalifier qui exécute une étape — ni amendement, ni changement d'état ou de phase. */
    private StepChange setActor(SubjectJourney journey, JourneyPlan plan, int stepNumber, JourneyPlan.Actor actor,
            boolean validatedCurrent) {
        if (plan.isEmpty() || journey.getPhase() == null || journey.getPhase() == JourneyPhase.CLOS) {
            return new StepChange(StepOutcome.NOT_EXECUTING, plan);
        }
        if (stepNumber < 1 || stepNumber > plan.steps().size()) {
            return new StepChange(StepOutcome.NO_SUCH_STEP, plan);
        }
        JourneyPlan updated = plan.withActor(stepNumber - 1, actor);
        OffsetDateTime now = OffsetDateTime.now(clock);
        journey.setPlanJson(updated.toJson());
        if (validatedCurrent) {
            journey.setValidatedPlanJson(updated.toJson()); // une qualification n'est pas un amendement
        }
        SubjectJourney saved = save(journey, now);
        record(saved, SubjectJourneyEvent.STEP_ACTOR_SET, stepNumber + " · " + actor.name());
        return new StepChange(StepOutcome.ACTOR_SET, updated);
    }

    /**
     * <b>L'agent détaille une étape en sous-étapes</b> (F-208 / SF-208-01) : la liste reçue
     * <b>remplace</b> la précédente (idempotent). Mêmes gardes qu'une étape avancée ; l'avancement n'est
     * pas un amendement — plan courant et plan validé sont réécrits ensemble.
     *
     * @param stepNumber le rang de l'étape, à partir de 1
     */
    @Transactional
    public StepChange updateSubSteps(UUID userId, UUID workspaceId, Integer chantier, int stepNumber,
            java.util.List<JourneyPlan.SubStep> subSteps) {
        SubjectJourney journey = target(userId, workspaceId, chantier);
        JourneyPlan plan = JourneyPlan.fromJson(journey.getPlanJson());
        if (!journey.isGuided()) {
            return new StepChange(StepOutcome.NOT_GUIDED, plan);
        }
        boolean validatedCurrent = journey.getValidatedVersion() != null
                && journey.getValidatedVersion() == journey.getPlanVersion();
        if (!validatedCurrent || (journey.getPhase() != JourneyPhase.EXECUTION
                && journey.getPhase() != JourneyPhase.VERIFICATION)) {
            return new StepChange(StepOutcome.NOT_EXECUTING, plan);
        }
        if (stepNumber < 1 || stepNumber > plan.steps().size()) {
            return new StepChange(StepOutcome.NO_SUCH_STEP, plan);
        }
        JourneyPlan updated = plan.withSubSteps(stepNumber - 1, subSteps);
        OffsetDateTime now = OffsetDateTime.now(clock);
        journey.setPlanJson(updated.toJson());
        journey.setValidatedPlanJson(updated.toJson());
        SubjectJourney saved = save(journey, now);
        JourneyPlan.Step step = updated.steps().get(stepNumber - 1);
        record(saved, SubjectJourneyEvent.SUB_STEPS_UPDATED,
                stepNumber + " · " + step.subStepsDone() + "/" + step.subSteps().size());
        return new StepChange(StepOutcome.UPDATED, updated);
    }

    /**
     * <b>Retour en Investigation</b> (SF-176-05) : une découverte contredit le diagnostic, ou une
     * vérification a échoué. Le plan (et sa dernière version validée) est gardé ; la porte se referme.
     *
     * @throws InvalidJourneyException raison vide
     */
    @Transactional
    public boolean reopenInvestigation(UUID userId, UUID workspaceId, String reason) {
        return reopenInvestigation(userId, workspaceId, null, reason);
    }

    /** Même geste, sur le chantier ouvert {@code chantier} ({@code null} = le focus) — F-206. */
    @Transactional
    public boolean reopenInvestigation(UUID userId, UUID workspaceId, Integer chantier, String reason) {
        String cleanReason = JourneyPlan.bound(reason, MAX_REASON);
        if (cleanReason == null) {
            throw new InvalidJourneyException("reason est requise : ce qui contredit le diagnostic.");
        }
        SubjectJourney journey = target(userId, workspaceId, chantier);
        if (!journey.isGuided() || journey.getPhase() == null || journey.getPhase() == JourneyPhase.CLOS) {
            return false;
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        journey.setDiagnosisProposedAt(null);
        journey.setCloseProposedAt(null);
        moveTo(journey, JourneyPhase.INVESTIGATION, now);
        SubjectJourney saved = save(journey, now);
        record(saved, SubjectJourneyEvent.REOPENED, cleanReason);
        return true;
    }

    /**
     * [Clore le sujet] (SF-176-05) : le chantier guidé est clos <b>et le terminal revient en Libre</b>
     * (SF-176-07, D1) — la porte s'ouvre, le plan clos reste consultable.
     */
    @Transactional
    public SubjectJourney close(UUID userId, UUID workspaceId) {
        return close(userId, workspaceId, null);
    }

    /**
     * [Clore] le chantier ouvert {@code chantier} ({@code null} = le focus) — F-206. Clore un chantier
     * qui n'est pas le focus ne change rien au focus. Clore le focus alors que d'autres chantiers restent
     * ouverts met le plus récent d'entre eux au focus, et le sujet <b>reste guidé</b> ; clore le dernier
     * ramène le terminal en Libre (SF-176-07). Rend le focus.
     */
    @Transactional
    public SubjectJourney close(UUID userId, UUID workspaceId, Integer chantier) {
        workspaceService.requireOwned(userId, workspaceId); // 404 — TOUJOURS en premier
        SubjectJourney journey = requireGuided(userId, workspaceId, chantier);
        return doClose(journey, userId, workspaceId, null);
    }

    /**
     * <b>La clôture écrite</b> (F-261 / SF-261-01) : l'utilisateur a demandé par écrit de clore le chantier
     * {@code chantier} — même geste que [Clore], mais seulement sur un chantier dont la clôture serait proposée :
     * en <b>Vérification</b>, <b>toutes</b> ses étapes vérifiées. Le canal ({@code écrit « citation »}) est
     * journalisé dans {@link SubjectJourneyEvent#CLOSED}. Rend le focus.
     *
     * @throws InvalidJourneyException chantier non ouvert, pas en Vérification, ou une étape non vérifiée
     */
    @Transactional
    public SubjectJourney closeOnUserWords(UUID userId, UUID workspaceId, int chantier, String channel) {
        workspaceService.requireOwned(userId, workspaceId); // 404 — TOUJOURS en premier
        SubjectJourney journey = requireGuided(userId, workspaceId, chantier);
        JourneyPlan plan = JourneyPlan.fromJson(journey.getPlanJson());
        if (journey.getPhase() != JourneyPhase.VERIFICATION || plan.isEmpty()
                || !plan.steps().stream().allMatch(s -> s.status() == JourneyPlan.StepStatus.VERIFIE)) {
            throw new InvalidJourneyException("Le chantier " + chantier + " n'est pas prêt à clore (phase "
                    + (journey.getPhase() == null ? "?" : journey.getPhase().label()) + ") : seul un chantier en "
                    + "Vérification dont TOUTES les étapes sont vérifiées se clôt par écrit. Sinon, c'est le bouton "
                    + "[Clore] de sa carte.");
        }
        return doClose(journey, userId, workspaceId, "chantier " + chantier + " · " + channel);
    }

    private SubjectJourney doClose(SubjectJourney journey, UUID userId, UUID workspaceId, String detail) {
        if (journey.getPhase() == JourneyPhase.CLOS) {
            throw new InvalidJourneyException("Ce sujet n'est pas en mode guidé.");
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        journey.setCloseProposedAt(null);
        journey.setDiagnosisProposedAt(null);
        moveTo(journey, JourneyPhase.CLOS, now);
        record(journey, SubjectJourneyEvent.CLOSED, detail); // journalisé en Guidé (mesure SF-176-06)
        archive(journey, now); // SF-176-11 : le chantier clos reste consultable
        if (journey.getParkedRow() != null) {
            return focusAfter(journey, userId, workspaceId); // F-206 : le focus n'a pas bougé
        }
        java.util.List<SubjectJourneyChantier> stillOpen = openRows(journey);
        if (!stillOpen.isEmpty()) {
            // F-206 : d'autres chantiers restent ouverts — le plus récent prend le focus, on reste guidé.
            loadFocus(journey, stillOpen.get(stillOpen.size() - 1));
            return withOpenChantiers(save(journey, now));
        }
        journey.setMode(JourneyMode.LIBRE);
        // SF-176-11 : un chantier clos rouvre la question — l'agent pourra proposer le suivant.
        journey.setGuidedDeclinedAt(null);
        return save(journey, now);
    }

    /** [Pas encore] : la proposition de clôture est écartée (SF-176-05). */
    @Transactional
    public SubjectJourney dismissClose(UUID userId, UUID workspaceId) {
        return dismissClose(userId, workspaceId, null);
    }

    /** [Pas encore] sur le chantier {@code chantier} ({@code null} = le focus) — F-206. Rend le focus. */
    @Transactional
    public SubjectJourney dismissClose(UUID userId, UUID workspaceId, Integer chantier) {
        workspaceService.requireOwned(userId, workspaceId); // 404 — TOUJOURS en premier
        SubjectJourney journey = requireGuided(userId, workspaceId, chantier);
        OffsetDateTime now = OffsetDateTime.now(clock);
        journey.setCloseProposedAt(null);
        return focusAfter(save(journey, now), userId, workspaceId);
    }

    private SubjectJourney requireGuided(UUID userId, UUID workspaceId, Integer chantier) {
        SubjectJourney journey = target(userId, workspaceId, chantier);
        if (journey.getCreatedAt() == null || !journey.isGuided() || journey.getPhase() == null) {
            throw new InvalidJourneyException("Ce sujet n'est pas en mode guidé.");
        }
        return journey;
    }

    static final int MAX_DIAGNOSIS = 2_000;

    /** FAIBLE, MOYENNE ou ELEVEE ; une confiance illisible vaut MOYENNE. */
    static String confidenceOf(String raw) {
        if (raw == null) {
            return "MOYENNE";
        }
        String v = java.text.Normalizer.normalize(raw.strip().toUpperCase(java.util.Locale.ROOT),
                java.text.Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        if (v.startsWith("FAIB") || v.equals("LOW")) {
            return "FAIBLE";
        }
        if (v.startsWith("ELEV") || v.equals("HIGH") || v.startsWith("HAUT")) {
            return "ELEVEE";
        }
        return "MOYENNE";
    }

    private static JourneyPlan.StepStatus parseStepStatus(String raw) {
        String v = raw == null ? "" : java.text.Normalizer.normalize(raw.strip().toUpperCase(java.util.Locale.ROOT),
                java.text.Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        return switch (v) {
            case "FAIT", "DONE" -> JourneyPlan.StepStatus.FAIT;
            case "VERIFIE", "VERIFIED", "OK" -> JourneyPlan.StepStatus.VERIFIE;
            case "ECHEC", "FAILED", "KO" -> JourneyPlan.StepStatus.ECHEC;
            case "BLOQUE", "BLOCKED" -> JourneyPlan.StepStatus.BLOQUE;
            case "A_FAIRE", "TODO" -> JourneyPlan.StepStatus.A_FAIRE;
            default -> throw new InvalidJourneyException("status est FAIT, VERIFIE, ECHEC, BLOQUE ou A_FAIRE.");
        };
    }

    /** Le résultat d'un plan posé : l'issue et la version courante. */
    public record PlanChange(PlanOutcome outcome, int version) {
    }

    /**
     * <b>L'agent pose (ou amende) le plan structuré du sujet</b> (SF-176-03). Le terminal est celui du
     * tour. Le sujet passe (ou revient) en phase <b>Plan</b> : rien de ce qui modifie ne passera la
     * porte avant que l'utilisateur ait validé cette version (Q2, Q3).
     *
     * <p>Une étape inchangée garde son avancement (fait, vérifié) : amender n'efface pas le travail
     * accompli.</p>
     */
    @Transactional
    public PlanChange setPlan(UUID userId, UUID workspaceId, JourneyPlan plan) {
        return setPlan(userId, workspaceId, null, plan);
    }

    /** Même geste, sur le chantier ouvert {@code chantier} ({@code null} = le focus) — F-206. */
    @Transactional
    public PlanChange setPlan(UUID userId, UUID workspaceId, Integer chantier, JourneyPlan plan) {
        return setPlan(userId, workspaceId, chantier, plan, false);
    }

    /**
     * Même geste, en disant si l'amendement <b>garde l'objectif</b> du chantier (F-222 / SF-222-01). Un amendement
     * dans l'objectif, sur un plan validé et courant (aucun autre amendement en attente), en Exécution ou en
     * Vérification, s'applique <b>sans clic</b> : la nouvelle version est validée d'office, l'événement
     * {@link SubjectJourneyEvent#PLAN_AMENDED_IN_SCOPE} le journalise. Le premier plan d'un chantier garde le clic.
     */
    @Transactional
    public PlanChange setPlan(UUID userId, UUID workspaceId, Integer chantier, JourneyPlan plan,
            boolean sameObjective) {
        SubjectJourney journey = target(userId, workspaceId, chantier);
        if (!journey.isGuided()) {
            return new PlanChange(PlanOutcome.NOT_GUIDED, journey.getPlanVersion());
        }
        if (journey.getPhase() == JourneyPhase.CLOS) {
            return new PlanChange(PlanOutcome.CLOSED, journey.getPlanVersion());
        }
        // SF-176-05 : on sort de l'Investigation par un diagnostic que l'utilisateur confirme.
        if (journey.getPhase() == JourneyPhase.INVESTIGATION) {
            return new PlanChange(PlanOutcome.NEEDS_DIAGNOSIS, journey.getPlanVersion());
        }
        if (plan == null || plan.isEmpty()) {
            return new PlanChange(PlanOutcome.EMPTY, journey.getPlanVersion());
        }
        JourneyPlan previous = JourneyPlan.fromJson(journey.getPlanJson());
        JourneyPlan carried = carryProgress(plan, previous);
        boolean amendment = journey.getValidatedVersion() != null;
        OffsetDateTime now = OffsetDateTime.now(clock);
        boolean inScope = sameObjective && amendment && journey.getValidatedVersion() == journey.getPlanVersion()
                && (journey.getPhase() == JourneyPhase.EXECUTION || journey.getPhase() == JourneyPhase.VERIFICATION);
        // F-222 / SF-222-04 : une étape externe nouvelle ou modifiée n'entre jamais sans clic, même « dans l'objectif ».
        String external = inScope ? newExternalStep(JourneyPlan.fromJson(journey.getValidatedPlanJson()), plan) : null;
        if (inScope && external == null) {
            journey.setPlanJson(carried.toJson());
            journey.setPlanVersion(journey.getPlanVersion() + 1);
            journey.setValidatedVersion(journey.getPlanVersion());
            journey.setValidatedPlanJson(journey.getPlanJson());
            moveTo(journey, JourneyPhase.EXECUTION, now);
            SubjectJourney saved = save(journey, now);
            recordVersion(saved, carried, now, SubjectJourneyPlanVersion.ORIGIN_IN_SCOPE);
            record(saved, SubjectJourneyEvent.PLAN_AMENDED_IN_SCOPE, "chantier " + saved.getChantierNumber()
                    + " · v" + saved.getPlanVersion() + " · " + carried.steps().size() + " étapes · même objectif");
            return new PlanChange(PlanOutcome.AMENDMENT_APPLIED, saved.getPlanVersion());
        }
        journey.setPlanJson(carried.toJson());
        journey.setPlanVersion(journey.getPlanVersion() + 1);
        moveTo(journey, JourneyPhase.PLAN, now);
        SubjectJourney saved = save(journey, now);
        recordVersion(saved, carried, now,
                amendment ? SubjectJourneyPlanVersion.ORIGIN_AMENDMENT : SubjectJourneyPlanVersion.ORIGIN_PLAN);
        record(saved, amendment ? SubjectJourneyEvent.PLAN_AMENDED : SubjectJourneyEvent.PLAN_SET,
                "v" + saved.getPlanVersion() + " · " + carried.steps().size() + " étapes"
                        + (external != null ? " · étape externe « " + external + " » : à revalider" : ""));
        if (external != null) {
            return new PlanChange(PlanOutcome.AMENDMENT_EXTERNAL, saved.getPlanVersion());
        }
        return new PlanChange(amendment ? PlanOutcome.AMENDMENT : PlanOutcome.SET, saved.getPlanVersion());
    }

    /**
     * Le titre de la première étape EXTERNE de {@code next} absente du plan validé ou modifiée depuis (même titre,
     * contenu différent), ou {@code null} (F-222 / SF-222-04). Une étape externe déjà validée telle quelle reste
     * couverte par la validation de l'utilisateur.
     */
    static String newExternalStep(JourneyPlan validated, JourneyPlan next) {
        java.util.List<JourneyPlan.Step> known = validated == null ? java.util.List.of() : validated.steps();
        for (JourneyPlan.Step step : next.steps()) {
            if (step.risk() != JourneyPlan.Risk.EXTERNE) {
                continue;
            }
            boolean covered = known.stream().anyMatch(k -> k.risk() == JourneyPlan.Risk.EXTERNE
                    && k.title().equals(step.title()) && java.util.Objects.equals(k.content(), step.content()));
            if (!covered) {
                return step.title();
            }
        }
        return null;
    }

    /**
     * <b>[Valider le plan]</b> (SF-176-03, décision Q3) : un clic valide le plan entier. La version
     * validée doit être celle que l'utilisateur a sous les yeux — un plan amendé entre-temps se revalide.
     * Le sujet passe en <b>Exécution</b>.
     *
     * @param version la version vue à l'écran ; {@code null} = la version courante
     * @throws InvalidJourneyException sujet non guidé, pas en phase Plan, sans plan, ou version dépassée
     */
    @Transactional
    public SubjectJourney validatePlan(UUID userId, UUID workspaceId, Integer version) {
        return validatePlan(userId, workspaceId, null, version);
    }

    /** [Valider le plan] du chantier ouvert {@code chantier} ({@code null} = le focus) — F-206. Rend le focus. */
    @Transactional
    public SubjectJourney validatePlan(UUID userId, UUID workspaceId, Integer chantier, Integer version) {
        return validatePlan(userId, workspaceId, chantier, version, CHANNEL_CLICK);
    }

    /** Le canal d'une validation faite par le bouton [Valider] (F-222 / SF-222-04). */
    public static final String CHANNEL_CLICK = "clic";

    /**
     * Même geste, en disant par quel <b>canal</b> l'utilisateur a validé (F-222 / SF-222-04) : {@link #CHANNEL_CLICK},
     * ou {@code écrit « citation »} pour l'outil {@code valider_plan}. Le canal est journalisé dans
     * {@link SubjectJourneyEvent#PLAN_VALIDATED}.
     */
    @Transactional
    public SubjectJourney validatePlan(UUID userId, UUID workspaceId, Integer chantier, Integer version,
            String channel) {
        workspaceService.requireOwned(userId, workspaceId); // 404 — TOUJOURS en premier
        SubjectJourney journey = target(userId, workspaceId, chantier);
        if (journey.getCreatedAt() == null) {
            throw new InvalidJourneyException("Ce sujet n'a pas de plan à valider.");
        }
        if (!journey.isGuided() || journey.getPhase() != JourneyPhase.PLAN) {
            throw new InvalidJourneyException("Il n'y a pas de plan en attente de validation.");
        }
        if (JourneyPlan.fromJson(journey.getPlanJson()).isEmpty()) {
            throw new InvalidJourneyException("Ce sujet n'a pas de plan à valider.");
        }
        if (version != null && version != journey.getPlanVersion()) {
            throw new InvalidJourneyException("Le plan a changé depuis (version " + journey.getPlanVersion()
                    + ") : relisez-le avant de le valider.");
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        boolean amendment = journey.getValidatedVersion() != null;
        journey.setValidatedVersion(journey.getPlanVersion());
        journey.setValidatedPlanJson(journey.getPlanJson());
        journey.setPlanValidatedAt(now);
        moveTo(journey, JourneyPhase.EXECUTION, now);
        SubjectJourney saved = save(journey, now);
        record(saved, SubjectJourneyEvent.PLAN_VALIDATED,
                "chantier " + saved.getChantierNumber() + " · v" + saved.getPlanVersion()
                        + (amendment ? " · amendement" : "")
                        + " · " + (channel == null || channel.isBlank() ? CHANNEL_CLICK : channel));
        return focusAfter(saved, userId, workspaceId);
    }

    /** Les attentes F-175 dont dépendent les étapes ; absent = la clé seule est montrée. */
    private fr.claudegateway.atelier.actions.TerminalActionService terminalActions;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTerminalActions(fr.claudegateway.atelier.actions.TerminalActionService terminalActions) {
        this.terminalActions = terminalActions;
    }

    /**
     * <b>L'état des attentes dont dépendent les étapes</b> (SF-176-03) : clé → {@code A_FAIRE},
     * {@code DEMANDE}, {@code FAIT}, {@code ANNULE}. Une clé sans attente n'y figure pas. Best-effort.
     */
    @Transactional(readOnly = true)
    public java.util.Map<String, String> waitsOn(UUID userId, fr.claudegateway.atelier.Workspace workspace,
            SubjectJourney journey) {
        java.util.Map<String, String> statuses = new java.util.LinkedHashMap<>();
        waitInfos(userId, workspace, journey).forEach((key, info) -> statuses.put(key, info.status()));
        return statuses;
    }

    /**
     * <b>Les attentes dont dépendent les étapes, détaillées</b> (F-220 / SF-220-01) : clé → état, qui doit agir,
     * à qui, depuis quand. Une clé sans attente n'y figure pas. Best-effort ; l'appelant a le terminal possédé.
     */
    @Transactional(readOnly = true)
    public java.util.Map<String, WaitInfo> waitInfos(UUID userId, fr.claudegateway.atelier.Workspace workspace,
            SubjectJourney journey) {
        java.util.Map<String, WaitInfo> infos = new java.util.LinkedHashMap<>();
        if (terminalActions == null || journey == null || workspace == null) {
            return infos;
        }
        // F-208 : les attentes de TOUS les chantiers ouverts — le tableau détaille chacun d'eux.
        java.util.List<JourneyPlan.Step> steps = new java.util.ArrayList<>(
                JourneyPlan.fromJson(journey.getPlanJson()).steps());
        for (SubjectJourneyChantier other : journey.getOtherOpenChantiers()) {
            steps.addAll(JourneyPlan.fromJson(other.getPlanJson()).steps());
        }
        for (JourneyPlan.Step step : steps) {
            if (step.waitsOn() == null || infos.containsKey(step.waitsOn())) {
                continue;
            }
            try {
                terminalActions.actionOfKey(userId, workspace, step.waitsOn())
                        .ifPresent(action -> infos.put(step.waitsOn(), waitInfo(action)));
            } catch (RuntimeException ex) {
                log.debug("Attente d'une étape illisible (best-effort) : {}", ex.getMessage());
            }
        }
        return infos;
    }

    /**
     * <b>Les attentes rangées sous chaque chantier ouvert</b> (F-227 / SF-227-01) — ouvertes, non fusionnées, et
     * qu'aucune étape n'attend déjà (celles-là, la ligne de l'étape les montre). Lues sous {@code user_id} ; l'appelant
     * a le terminal possédé. Best-effort : illisibles → rien.
     */
    @Transactional(readOnly = true)
    public java.util.Map<Integer, java.util.List<SubjectJourneyResponse.LinkedAttente>> linkedAttentes(UUID userId,
            UUID workspaceId, java.util.Map<String, WaitInfo> waits) {
        java.util.Map<Integer, java.util.List<SubjectJourneyResponse.LinkedAttente>> byChantier =
                new java.util.LinkedHashMap<>();
        if (terminalActions == null) {
            return byChantier;
        }
        java.util.Set<UUID> waited = new java.util.HashSet<>();
        if (waits != null) {
            waits.values().forEach(w -> {
                if (w != null && w.actionId() != null) {
                    waited.add(w.actionId());
                }
            });
        }
        try {
            for (fr.claudegateway.atelier.actions.TerminalAction a : terminalActions.openByChantier(userId, workspaceId)) {
                if (waited.contains(a.getId())) {
                    continue;
                }
                byChantier.computeIfAbsent(a.getChantierNumber(), k -> new java.util.ArrayList<>())
                        .add(new SubjectJourneyResponse.LinkedAttente(a.getId(), a.getDescription(),
                                a.getStatus() == null ? null : a.getStatus().name(),
                                a.getQui() == null ? null : a.getQui().name(), a.getPerson(), a.getCreatedAt()));
            }
        } catch (RuntimeException ex) {
            log.debug("Attentes rangées par chantier illisibles (best-effort) : {}", ex.getMessage());
        }
        return byChantier;
    }

    private static WaitInfo waitInfo(fr.claudegateway.atelier.actions.TerminalAction action) {
        String who = action.getRequestedTo() != null && !action.getRequestedTo().isBlank()
                ? action.getRequestedTo() : action.getPerson();
        return new WaitInfo(action.getStatus() == null ? null : action.getStatus().name(),
                action.getQui() == null ? null : action.getQui().name(),
                who == null || who.isBlank() ? null : who.strip(),
                action.getRequestedAt() != null ? action.getRequestedAt() : action.getCreatedAt(),
                action.getId());
    }

    /** Même lecture détaillée, depuis la route : {@code requireOwned} d'abord. */
    @Transactional(readOnly = true)
    public java.util.Map<String, WaitInfo> waitInfos(UUID userId, UUID workspaceId, SubjectJourney journey) {
        return waitInfos(userId, workspaceService.requireOwned(userId, workspaceId), journey);
    }

    /** Même lecture, depuis la route : {@code requireOwned} d'abord. */
    @Transactional(readOnly = true)
    public java.util.Map<String, String> waitsOn(UUID userId, UUID workspaceId, SubjectJourney journey) {
        return waitsOn(userId, workspaceService.requireOwned(userId, workspaceId), journey);
    }

    /**
     * Une étape au contenu identique (même rang) garde l'avancement qu'elle avait. F-208 : à rang et titre
     * égaux, les dépendances et les sous-étapes de l'ancienne étape sont reportées si le nouveau plan n'en
     * donne pas — amender n'efface ni la structure ni le travail détaillé.
     */
    static JourneyPlan carryProgress(JourneyPlan next, JourneyPlan previous) {
        JourneyPlan result = next;
        for (int i = 0; i < next.steps().size() && i < previous.steps().size(); i++) {
            JourneyPlan.Step before = previous.steps().get(i);
            JourneyPlan.Step now = result.steps().get(i);
            boolean sameTitle = java.util.Objects.equals(before.title(), now.title());
            if (sameTitle && now.dependsOn().isEmpty() && !before.dependsOn().isEmpty()) {
                result = result.withDependsOn(i, before.dependsOn());
            }
            if (sameTitle && now.subSteps().isEmpty() && !before.subSteps().isEmpty()) {
                result = result.withSubSteps(i, before.subSteps());
            }
            if (sameTitle && now.actor() == null && before.actor() != null) {
                result = result.withActor(i, before.actor()); // SF-219-06 : renvoyer le plan n'efface pas l'acteur
            }
            // SF-219-06 : l'acteur n'entre pas dans la comparaison — le préciser garde l'avancement.
            if (java.util.Objects.equals(result.steps().get(i).work(), before.work())
                    && before.status() != JourneyPlan.StepStatus.A_FAIRE) {
                result = result.withStep(i, before.status(), before.evidence());
            }
        }
        return result;
    }

    /** Raison d'une proposition : une phrase. */
    static final int MAX_REASON = 300;

    /**
     * Applique un mode : passer en Guidé <b>ouvre un chantier</b> si le sujet n'a jamais été guidé ou si
     * le précédent est clos (SF-176-11) ; tout choix explicite de mode efface la proposition en attente.
     */
    private SubjectJourney applyMode(SubjectJourney journey, JourneyMode mode, OffsetDateTime now, String title) {
        journey.setMode(mode);
        journey.setGuidedProposedAt(null);
        journey.setGuidedProposalReason(null);
        if (mode == JourneyMode.GUIDE
                && (journey.getPhase() == null || journey.getPhase() == JourneyPhase.CLOS)) {
            openChantier(journey, title, now);
        }
        return save(journey, now);
    }

    // ------------------------------------------------------------------ SF-176-11 : les chantiers

    /** Titre d'un chantier : une phrase. */
    static final int MAX_TITLE = 200;

    /** Les chantiers clos du sujet ; absent = archivage désactivé (formes historiques, tests). */
    private SubjectJourneyChantierRepository chantiers;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setChantiers(SubjectJourneyChantierRepository chantiers) {
        this.chantiers = chantiers;
    }

    /**
     * <b>Ouvre un nouveau chantier</b> (SF-176-11, D9) : numéro suivant, titre, Investigation, plan et
     * diagnostic <b>remis à zéro</b> — un nouveau chantier n'hérite jamais du plan de l'ancien. Un chantier
     * clos avant l'archivage (reprise) est archivé ici, avant d'être effacé.
     */
    void openChantier(SubjectJourney journey, String title, OffsetDateTime now) {
        if (journey.getPhase() == JourneyPhase.CLOS) {
            archive(journey, journey.getPhaseChangedAt() == null ? now : journey.getPhaseChangedAt());
        } else if (journey.hasOpenFocus()) {
            mirror(journey, now); // F-206 : le chantier courant reste OUVERT, intact, à côté du nouveau
        }
        int highest = chantiers == null || journey.getCreatedAt() == null ? 0
                : chantiers.maxNumber(journey.getUserId(), journey.getWorkspaceId());
        int number = Math.max(journey.getChantierNumber(), highest) + 1;
        String cleanTitle = JourneyPlan.bound(title, MAX_TITLE);
        journey.setChantierNumber(number);
        journey.setChantierTitle(cleanTitle == null ? "Chantier " + number : cleanTitle.replace('\n', ' '));
        journey.setChantierOpenedAt(now);
        journey.setPlanJson(null);
        journey.setPlanVersion(0);
        journey.setValidatedPlanJson(null);
        journey.setValidatedVersion(null);
        journey.setPlanValidatedAt(null);
        journey.setDiagnosis(null);
        journey.setDiagnosisEvidence(null);
        journey.setDiagnosisConfidence(null);
        journey.setDiagnosisProposedAt(null);
        journey.setCloseProposedAt(null);
        moveTo(journey, JourneyPhase.INVESTIGATION, now);
    }

    /**
     * Archive le chantier courant (titre, dates, diagnostic, plan validé final). Idempotent : un numéro
     * déjà archivé ne l'est pas deux fois.
     */
    void archive(SubjectJourney journey, OffsetDateTime closedAt) {
        if (chantiers == null) {
            return;
        }
        int number = Math.max(1, journey.getChantierNumber());
        if (journey.getChantierNumber() == 0) {
            journey.setChantierNumber(1); // parcours antérieur aux chantiers : c'était le premier
        }
        SubjectJourneyChantier row = journey.getParkedRow() != null ? journey.getParkedRow()
                : chantiers.findFirstByUserIdAndWorkspaceIdAndNumber(journey.getUserId(), journey.getWorkspaceId(),
                        number).orElse(null);
        if (row != null && !row.isOpen()) {
            return; // déjà archivé
        }
        if (row == null) {
            row = SubjectJourneyChantier.builder()
                    .userId(journey.getUserId())
                    .workspaceId(journey.getWorkspaceId())
                    .number(number)
                    .build();
        }
        boolean validated = journey.getValidatedPlanJson() != null;
        writeBack(journey, row, closedAt);
        row.setStatus(SubjectJourneyChantier.CLOSED);
        row.setTitle(journey.getChantierTitle() == null ? "Chantier " + number : journey.getChantierTitle());
        row.setOpenedAt(journey.getChantierOpenedAt() == null ? journey.getCreatedAt() : journey.getChantierOpenedAt());
        row.setClosedAt(closedAt);
        row.setPlanJson(validated ? journey.getValidatedPlanJson() : journey.getPlanJson());
        row.setPlanVersion(validated ? journey.getValidatedVersion() : journey.getPlanVersion());
        chantiers.save(row);
    }

    /** Les chantiers clos du sujet, le plus récent d'abord. 404 sur un terminal d'autrui. */
    @Transactional(readOnly = true)
    public java.util.List<SubjectJourneyChantier> closedChantiers(UUID userId, UUID workspaceId) {
        workspaceService.requireOwned(userId, workspaceId); // 404 — TOUJOURS en premier
        return chantiers == null ? java.util.List.of()
                : chantiers.findByUserIdAndWorkspaceIdAndStatusOrderByNumberDesc(userId, workspaceId,
                        SubjectJourneyChantier.CLOSED);
    }

    /** Combien de chantiers clos (l'en-tête dit « Chantiers : N — voir »). Lecture déjà possédée. */
    @Transactional(readOnly = true)
    public long closedChantierCount(UUID userId, UUID workspaceId) {
        return chantiers == null ? 0
                : chantiers.countByUserIdAndWorkspaceIdAndStatus(userId, workspaceId, SubjectJourneyChantier.CLOSED);
    }

    // ------------------------------------------------------------------ F-208 : l'historique des versions

    /** L'historique des versions du plan ; absent = pas d'historique (formes historiques, tests). */
    private SubjectJourneyPlanVersionRepository planVersions;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPlanVersions(SubjectJourneyPlanVersionRepository planVersions) {
        this.planVersions = planVersions;
    }

    /** Une version du plan, avec ce qui a changé depuis la précédente. */
    public record PlanVersionView(SubjectJourneyPlanVersion row, JourneyPlan plan, JourneyPlan.Changes changes) {
    }

    /**
     * Écrit la version posée dans l'historique (F-208 / SF-208-02). <b>Best-effort</b> : un historique qui
     * casse ne casse pas le plan qu'il raconte.
     */
    private void recordVersion(SubjectJourney journey, JourneyPlan plan, OffsetDateTime now, String origin) {
        if (planVersions == null) {
            return;
        }
        try {
            planVersions.save(SubjectJourneyPlanVersion.builder()
                    .userId(journey.getUserId())
                    .workspaceId(journey.getWorkspaceId())
                    .chantierNumber(Math.max(1, journey.getChantierNumber()))
                    .version(journey.getPlanVersion())
                    .planJson(plan.toJson())
                    .origin(origin)
                    .createdAt(now)
                    .build());
        } catch (RuntimeException ex) {
            log.debug("Historique du plan ignoré (best-effort) : {}", ex.getMessage());
        }
    }

    /**
     * Les versions du plan du chantier {@code chantier}, de la plus ancienne à la plus récente, chacune avec
     * ce qui a changé depuis la précédente (F-208 / SF-208-02). 404 sur un terminal d'autrui. Vide pour un
     * chantier sans historique (plans posés avant F-208).
     */
    @Transactional(readOnly = true)
    public java.util.List<PlanVersionView> planVersions(UUID userId, UUID workspaceId, int chantier) {
        workspaceService.requireOwned(userId, workspaceId); // 404 — TOUJOURS en premier
        if (planVersions == null) {
            return java.util.List.of();
        }
        java.util.List<PlanVersionView> views = new java.util.ArrayList<>();
        JourneyPlan previous = null;
        for (SubjectJourneyPlanVersion row : planVersions
                .findByUserIdAndWorkspaceIdAndChantierNumberOrderByVersionAscCreatedAtAsc(userId, workspaceId,
                        chantier)) {
            JourneyPlan plan = JourneyPlan.fromJson(row.getPlanJson());
            views.add(new PlanVersionView(row, plan, JourneyPlan.changes(previous, plan)));
            previous = plan;
        }
        return java.util.List.copyOf(views);
    }

    // ------------------------------------------------------------------ F-206 : plusieurs chantiers ouverts

    /**
     * <b>Ouvre un chantier de plus</b>, à côté des autres (F-206) — le geste de l'utilisateur. Le sujet
     * doit déjà être guidé avec un chantier ouvert (le premier s'ouvre depuis le menu). Le nouveau
     * chantier prend le focus ; les autres restent ouverts, intacts.
     *
     * @throws InvalidJourneyException sujet non guidé
     */
    @Transactional
    public SubjectJourney openAlongside(UUID userId, UUID workspaceId, String title) {
        workspaceService.requireOwned(userId, workspaceId); // 404 — TOUJOURS en premier
        SubjectJourney journey = find(userId, workspaceId).orElse(null);
        if (journey == null || !journey.isGuided() || !journey.hasOpenFocus()) {
            throw new InvalidJourneyException("Passez d'abord le sujet en mode guidé : le premier chantier "
                    + "s'ouvre depuis le menu.");
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        openChantier(journey, title, now);
        SubjectJourney saved = save(journey, now);
        record(saved, SubjectJourneyEvent.CHANTIER_OPENED, "chantier " + saved.getChantierNumber());
        return withOpenChantiers(saved);
    }

    /**
     * <b>Bascule</b> le focus sur le chantier ouvert {@code chantier} (F-206) : son état est rechargé tel
     * quel ; le chantier quitté reste ouvert, intact. Sans effet sur le focus courant.
     *
     * @throws InvalidJourneyException le chantier n'est pas ouvert
     */
    @Transactional
    public SubjectJourney focus(UUID userId, UUID workspaceId, int chantier) {
        workspaceService.requireOwned(userId, workspaceId); // 404 — TOUJOURS en premier
        SubjectJourney journey = find(userId, workspaceId).orElse(null);
        if (journey != null && journey.hasOpenFocus() && journey.getChantierNumber() == chantier) {
            return withOpenChantiers(journey);
        }
        SubjectJourneyChantier row = journey == null ? null : openRow(journey, chantier);
        if (row == null) {
            throw notOpen(chantier);
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        if (journey.hasOpenFocus()) {
            mirror(journey, now); // le chantier quitté reste ouvert, à jour
        }
        loadFocus(journey, row);
        SubjectJourney saved = save(journey, now);
        record(saved, SubjectJourneyEvent.CHANTIER_FOCUSED, "chantier " + chantier);
        return withOpenChantiers(saved);
    }

    // ------------------------------------------------------------------ F-292 : déplacer un chantier

    /** Les opérations SQL du déplacement ; absentes = déplacement indisponible (formes historiques, tests). */
    private ChantierRelocationStore relocation;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setRelocation(ChantierRelocationStore relocation) {
        this.relocation = relocation;
    }

    /** Un chantier déplacé : son ancien numéro, le nouveau, son titre, s'il est ouvert, les attentes qui ont suivi. */
    public record Relocation(int from, int to, String title, boolean open, int attentes) {
    }

    /**
     * Les numéros des chantiers d'un sujet, ouverts et clos, focus compris même s'il n'a pas encore de ligne
     * (F-292 / SF-292-03). Lecture déjà possédée.
     */
    public java.util.List<Integer> chantierNumbers(UUID userId, UUID workspaceId) {
        java.util.TreeSet<Integer> numbers = new java.util.TreeSet<>();
        if (chantiers != null) {
            for (SubjectJourneyChantier row : chantiers.findByUserIdAndWorkspaceIdOrderByNumberAsc(userId,
                    workspaceId)) {
                numbers.add(row.getNumber());
            }
        }
        find(userId, workspaceId).filter(j -> j.getPhase() != null && j.getChantierNumber() > 0)
                .ifPresent(j -> numbers.add(j.getChantierNumber()));
        return java.util.List.copyOf(numbers);
    }

    /**
     * <b>Déplace le chantier {@code number}</b> du sujet {@code sourceId} vers {@code targetId} (F-292 / SF-292-03) :
     * il prend le numéro suivant de la cible (jamais de collision), son plan, son historique, ses attentes et sa
     * mise en sourdine le suivent. Le focus de la source passe au plus récent de ses autres chantiers ouverts, ou la
     * source revient en Libre. Dans la cible, un chantier ouvert prend le focus s'il n'y en a pas, sinon il s'ajoute
     * aux chantiers ouverts.
     *
     * @throws InvalidJourneyException chantier inconnu, même sujet, ou déplacement indisponible
     */
    @Transactional
    public Relocation relocateChantier(UUID userId, UUID sourceId, int number, UUID targetId) {
        workspaceService.requireOwned(userId, sourceId); // 404 — TOUJOURS en premier
        workspaceService.requireOwned(userId, targetId);
        if (chantiers == null || relocation == null) {
            throw new InvalidJourneyException("Le déplacement de chantier n'est pas disponible.");
        }
        if (sourceId.equals(targetId)) {
            throw new InvalidJourneyException("Le chantier est déjà dans ce sujet.");
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        SubjectJourney source = find(userId, sourceId).orElse(null);
        JourneyMode sourceMode = source == null ? null : source.getMode();
        boolean wasFocus = source != null && source.getPhase() != null && source.getChantierNumber() == number;
        if (wasFocus) {
            // Le focus vit dans le parcours : il est écrit dans sa ligne AVANT de partir (clos → archivé).
            if (source.getPhase() == JourneyPhase.CLOS) {
                archive(source, source.getPhaseChangedAt() == null ? now : source.getPhaseChangedAt());
            } else {
                mirror(source, now);
            }
        }
        SubjectJourneyChantier row = chantiers.findFirstByUserIdAndWorkspaceIdAndNumber(userId, sourceId, number)
                .orElseThrow(() -> new InvalidJourneyException(
                        "Le chantier " + number + " n'existe pas dans ce sujet."));
        String title = row.getTitle() == null ? "Chantier " + number : row.getTitle();
        boolean open = row.isOpen();
        SubjectJourney targetBefore = find(userId, targetId).orElse(null);
        int to = Math.max(targetBefore == null ? 0 : targetBefore.getChantierNumber(),
                chantiers.maxNumber(userId, targetId)) + 1;
        ChantierRelocationStore.Moved moved = relocation.moveChantier(userId, sourceId, number, targetId, to);

        // La source : son focus est parti.
        if (wasFocus) {
            SubjectJourney left = find(userId, sourceId).orElseThrow();
            java.util.List<SubjectJourneyChantier> stillOpen =
                    chantiers.findByUserIdAndWorkspaceIdAndStatusOrderByNumberAsc(userId, sourceId,
                            SubjectJourneyChantier.OPEN);
            if (!stillOpen.isEmpty()) {
                loadFocus(left, stillOpen.get(stillOpen.size() - 1));
            } else {
                clearFocus(left, now);
            }
            save(left, now);
        }

        // La cible : le numéro suivant lui est acquis ; un chantier ouvert sans focus en face prend le focus.
        SubjectJourney target = find(userId, targetId).orElseGet(() -> blank(userId, targetId));
        SubjectJourneyChantier landed = chantiers.findFirstByUserIdAndWorkspaceIdAndNumber(userId, targetId, to)
                .orElseThrow();
        if (open && !target.hasOpenFocus()) {
            if (target.getPhase() == JourneyPhase.CLOS) {
                archive(target, target.getPhaseChangedAt() == null ? now : target.getPhaseChangedAt());
            }
            loadFocus(target, landed);
            target.setMode(sourceMode == null || sourceMode == JourneyMode.LIBRE ? JourneyMode.GUIDE : sourceMode);
        } else if (target.getCreatedAt() == null) {
            target.setChantierNumber(to); // le prochain chantier ouvert ici prendra to + 1
        }
        save(target, now);
        log.info("Chantier déplacé (F-292) : {}#{} → {}#{} ({} attente(s))", sourceId, number, targetId, to,
                moved.attentes());
        return new Relocation(number, to, title, open, moved.attentes());
    }

    /** La source n'a plus de chantier ouvert : retour en Libre, focus effacé, numérotation conservée. */
    private static void clearFocus(SubjectJourney journey, OffsetDateTime now) {
        journey.setPhase(null);
        journey.setPhaseChangedAt(now);
        journey.setChantierTitle(null);
        journey.setChantierOpenedAt(null);
        journey.setPlanJson(null);
        journey.setPlanVersion(0);
        journey.setValidatedPlanJson(null);
        journey.setValidatedVersion(null);
        journey.setPlanValidatedAt(null);
        journey.setDiagnosis(null);
        journey.setDiagnosisEvidence(null);
        journey.setDiagnosisConfidence(null);
        journey.setDiagnosisProposedAt(null);
        journey.setCloseProposedAt(null);
        journey.setMode(JourneyMode.LIBRE);
    }

    /**
     * <b>Ferme un chantier inactif</b> (F-295 / SF-295-02) — appelé par la tâche de fond, sous le {@code user_id} et le
     * {@code workspace_id} de la ligne candidate. La fermeture est conditionnelle (encore ouvert, toujours sans geste
     * depuis {@code threshold}) : un seul pod la gagne, et un geste survenu entre-temps l'annule. Rien n'est perdu : le
     * plan (même un amendement non validé), le diagnostic et les preuves restent tels quels ; la phase quittée est
     * notée pour la réouverture. Si c'était le focus : le chantier ouvert le plus récent le prend, sinon le sujet
     * revient en Libre — sans toucher à la date de dernier geste des autres chantiers.
     *
     * @return vrai si ce passage a fermé le chantier
     */
    @Transactional
    public boolean autoCloseIdle(SubjectJourneyChantier candidate, OffsetDateTime threshold, OffsetDateTime now) {
        if (chantiers == null || candidate == null || candidate.getId() == null || candidate.getUserId() == null) {
            return false;
        }
        if (chantiers.closeIfIdle(candidate.getId(), candidate.getUserId(), threshold, now) != 1) {
            return false; // déjà fermé (autre pod), ou un geste est arrivé entre-temps
        }
        UUID userId = candidate.getUserId();
        UUID workspaceId = candidate.getWorkspaceId();
        int number = candidate.getNumber();
        SubjectJourney journey = find(userId, workspaceId).orElse(null);
        if (journey != null && journey.getChantierNumber() == number && journey.hasOpenFocus()) {
            journey.setCloseProposedAt(null);
            journey.setDiagnosisProposedAt(null);
            java.util.List<SubjectJourneyChantier> stillOpen = openRows(journey);
            if (!stillOpen.isEmpty()) {
                loadFocus(journey, stillOpen.get(stillOpen.size() - 1));
            } else {
                moveTo(journey, JourneyPhase.CLOS, now);
                journey.setMode(JourneyMode.LIBRE);
                journey.setGuidedDeclinedAt(null);
            }
            // Pas de save() : son miroir daterait la ligne du nouveau focus, qui paraîtrait active.
            journey.setUpdatedAt(now);
            journey = repository.save(journey);
        }
        long idleDays = candidate.getUpdatedAt() == null ? 0
                : java.time.Duration.between(candidate.getUpdatedAt(), now).toDays();
        record(journey != null ? journey : blank(userId, workspaceId), SubjectJourneyEvent.CHANTIER_AUTO_CLOSED,
                "chantier " + number + " · inactif depuis " + idleDays + " j · phase "
                        + (candidate.getPhase() == null ? "?" : candidate.getPhase().name()));
        return true;
    }

    /**
     * <b>Rouvre un chantier fermé automatiquement</b> (F-295 / SF-295-02) — le clic [Rouvrir] ({@code channel} =
     * {@link #CHANNEL_CLICK}) ou une demande écrite vérifiée ({@code écrit « citation »}). Le chantier revient dans sa
     * phase d'avant, au focus, daté de maintenant (il ne se refermera pas au prochain passage) ; le sujet repasse en
     * Guidé ; le focus quitté reste ouvert, intact. Rend le focus.
     *
     * @throws InvalidJourneyException chantier inconnu, ouvert, ou clos par l'utilisateur
     */
    @Transactional
    public SubjectJourney reopenAutoClosed(UUID userId, UUID workspaceId, int number, String channel) {
        workspaceService.requireOwned(userId, workspaceId); // 404 — TOUJOURS en premier
        SubjectJourneyChantier row = chantiers == null ? null
                : chantiers.findFirstByUserIdAndWorkspaceIdAndNumber(userId, workspaceId, number).orElse(null);
        if (row == null || !row.isAutoClosed()) {
            throw new InvalidJourneyException("Le chantier " + number + " n'a pas été fermé automatiquement : il ne "
                    + "se rouvre pas ainsi.");
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        row.setStatus(SubjectJourneyChantier.OPEN);
        row.setPhase(row.getAutoClosedFrom());
        row.setAutoClosedFrom(null);
        row.setClosedAt(null);
        row.setUpdatedAt(now);
        chantiers.save(row);
        SubjectJourney journey = find(userId, workspaceId).orElseGet(() -> blank(userId, workspaceId));
        if (journey.hasOpenFocus() && journey.getChantierNumber() != number) {
            mirror(journey, now); // le focus quitté reste ouvert, à jour
        }
        loadFocus(journey, row);
        journey.setMode(JourneyMode.GUIDE);
        SubjectJourney saved = save(journey, now);
        record(saved, SubjectJourneyEvent.CHANTIER_REOPENED, "chantier " + number + " · "
                + (channel == null || channel.isBlank() ? CHANNEL_CLICK : channel));
        return withOpenChantiers(saved);
    }

    /**
     * Le parcours, avec la liste de ses <b>autres</b> chantiers ouverts (F-206) — ce que la porte, la note
     * du tour, le Cap et l'écran lisent. Lecture déjà possédée.
     */
    public SubjectJourney withOpenChantiers(SubjectJourney journey) {
        if (journey == null || journey.getParkedRow() != null) {
            return journey;
        }
        journey.setOtherOpenChantiers(journey.getCreatedAt() == null ? java.util.List.of()
                : java.util.List.copyOf(openRows(journey)));
        return journey;
    }

    /** Les chantiers ouverts autres que le focus, par numéro croissant. */
    private java.util.List<SubjectJourneyChantier> openRows(SubjectJourney journey) {
        if (chantiers == null) {
            return java.util.List.of();
        }
        java.util.List<SubjectJourneyChantier> rows = new java.util.ArrayList<>();
        for (SubjectJourneyChantier row : chantiers.findByUserIdAndWorkspaceIdAndStatusOrderByNumberAsc(
                journey.getUserId(), journey.getWorkspaceId(), SubjectJourneyChantier.OPEN)) {
            if (row.getNumber() != journey.getChantierNumber()) {
                rows.add(row);
            }
        }
        return rows;
    }

    private SubjectJourneyChantier openRow(SubjectJourney journey, int number) {
        if (chantiers == null) {
            return null;
        }
        return chantiers.findFirstByUserIdAndWorkspaceIdAndNumber(journey.getUserId(), journey.getWorkspaceId(), number)
                .filter(SubjectJourneyChantier::isOpen)
                .orElse(null);
    }

    private static InvalidJourneyException notOpen(int number) {
        return new InvalidJourneyException("Le chantier " + number + " n'est pas ouvert.");
    }

    /**
     * Le chantier visé par un geste (F-206) : le focus ({@code chantier} absent ou égal au focus), ou une
     * <b>vue de travail</b> d'un autre chantier ouvert — même mode que le sujet, enregistrée dans sa propre
     * ligne, jamais comme parcours.
     *
     * @throws InvalidJourneyException le chantier n'est pas ouvert
     */
    SubjectJourney target(UUID userId, UUID workspaceId, Integer chantier) {
        SubjectJourney journey = find(userId, workspaceId).orElseGet(() -> blank(userId, workspaceId));
        if (chantier == null || chantier == journey.getChantierNumber()) {
            return journey;
        }
        SubjectJourneyChantier row = journey.getCreatedAt() == null ? null : openRow(journey, chantier);
        if (row == null) {
            throw notOpen(chantier);
        }
        SubjectJourney view = SubjectJourney.builder()
                .workspaceId(journey.getWorkspaceId())
                .userId(journey.getUserId())
                .mode(journey.getMode())
                .createdAt(journey.getCreatedAt())
                .updatedAt(journey.getUpdatedAt())
                .build();
        copyInto(row, view);
        view.setParkedRow(row);
        return view;
    }

    /** Le focus à rendre après un geste : lui-même, ou relu si le geste visait un autre chantier. */
    private SubjectJourney focusAfter(SubjectJourney target, UUID userId, UUID workspaceId) {
        SubjectJourney focus = target.getParkedRow() == null ? target
                : find(userId, workspaceId).orElseGet(() -> blank(userId, workspaceId));
        return withOpenChantiers(focus);
    }

    /** Met un chantier ouvert au focus : le parcours en devient la copie de travail. */
    private static void loadFocus(SubjectJourney journey, SubjectJourneyChantier row) {
        copyInto(row, journey);
    }

    private static void copyInto(SubjectJourneyChantier row, SubjectJourney journey) {
        journey.setChantierNumber(row.getNumber());
        journey.setChantierTitle(row.getTitle());
        journey.setChantierOpenedAt(row.getOpenedAt());
        journey.setPhase(row.getPhase());
        journey.setPhaseChangedAt(row.getPhaseChangedAt());
        journey.setPlanJson(row.getPlanJson());
        journey.setPlanVersion(row.getPlanVersion() == null ? 0 : row.getPlanVersion());
        journey.setValidatedPlanJson(row.getValidatedPlanJson());
        journey.setValidatedVersion(row.getValidatedVersion());
        journey.setPlanValidatedAt(row.getPlanValidatedAt());
        journey.setDiagnosis(row.getDiagnosis());
        journey.setDiagnosisEvidence(row.getDiagnosisEvidence());
        journey.setDiagnosisConfidence(row.getDiagnosisConfidence());
        journey.setDiagnosisProposedAt(row.getDiagnosisProposedAt());
        journey.setCloseProposedAt(row.getCloseProposedAt());
    }

    /** Recopie l'état d'un chantier (focus ou vue) dans sa ligne ; le statut n'y est jamais touché. */
    private static void writeBack(SubjectJourney journey, SubjectJourneyChantier row, OffsetDateTime now) {
        row.setTitle(journey.getChantierTitle());
        row.setOpenedAt(journey.getChantierOpenedAt());
        row.setPhase(journey.getPhase());
        row.setPhaseChangedAt(journey.getPhaseChangedAt());
        row.setPlanJson(journey.getPlanJson());
        row.setPlanVersion(journey.getPlanVersion());
        row.setValidatedPlanJson(journey.getValidatedPlanJson());
        row.setValidatedVersion(journey.getValidatedVersion());
        row.setPlanValidatedAt(journey.getPlanValidatedAt());
        row.setDiagnosis(journey.getDiagnosis());
        row.setDiagnosisEvidence(journey.getDiagnosisEvidence());
        row.setDiagnosisConfidence(journey.getDiagnosisConfidence());
        row.setDiagnosisProposedAt(journey.getDiagnosisProposedAt());
        row.setCloseProposedAt(journey.getCloseProposedAt());
        row.setUpdatedAt(now);
    }

    /**
     * Recopie le chantier en focus, ouvert, dans sa ligne {@code OPEN} (F-206) — créée à la première
     * écriture (reprise des parcours d'avant F-206). Une archive close n'est jamais rouverte ici.
     */
    void mirror(SubjectJourney journey, OffsetDateTime now) {
        if (chantiers == null || journey.getParkedRow() != null || journey.getChantierNumber() <= 0
                || !journey.hasOpenFocus()) {
            return;
        }
        SubjectJourneyChantier row = chantiers.findFirstByUserIdAndWorkspaceIdAndNumber(journey.getUserId(),
                journey.getWorkspaceId(), journey.getChantierNumber()).orElse(null);
        if (row != null && !row.isOpen()) {
            return;
        }
        if (row == null) {
            row = SubjectJourneyChantier.builder()
                    .userId(journey.getUserId())
                    .workspaceId(journey.getWorkspaceId())
                    .number(journey.getChantierNumber())
                    .status(SubjectJourneyChantier.OPEN)
                    .build();
        }
        writeBack(journey, row, now);
        chantiers.save(row);
    }


    // ------------------------------------------------------------------ interne

    Optional<SubjectJourney> find(UUID userId, UUID workspaceId) {
        return repository.findByUserIdAndWorkspaceId(userId, workspaceId);
    }

    /** Un parcours non encore écrit : Libre, sans phase. {@code createdAt == null} le distingue. */
    static SubjectJourney blank(UUID userId, UUID workspaceId) {
        return SubjectJourney.builder()
                .userId(userId)
                .workspaceId(workspaceId)
                .mode(JourneyMode.LIBRE)
                .planVersion(0)
                .build();
    }

    void moveTo(SubjectJourney journey, JourneyPhase phase, OffsetDateTime now) {
        journey.setPhase(phase);
        journey.setPhaseChangedAt(now);
    }

    SubjectJourney save(SubjectJourney journey, OffsetDateTime now) {
        if (journey.getParkedRow() != null) {
            // F-206 : la vue d'un chantier qui n'est pas le focus s'enregistre dans SA ligne, jamais
            // comme parcours (même clé que le focus : ce serait l'écraser).
            writeBack(journey, journey.getParkedRow(), now);
            chantiers.save(journey.getParkedRow());
            return journey;
        }
        if (journey.getCreatedAt() == null) {
            journey.setCreatedAt(now);
        }
        journey.setUpdatedAt(now);
        SubjectJourney saved = repository.save(journey);
        mirror(saved, now);
        return saved;
    }

    /**
     * Journalise un geste du parcours (mesure SF-176-06). <b>Best-effort</b> : un journal qui casse ne
     * doit jamais casser le geste qu'il raconte.
     */
    void record(SubjectJourney journey, String type, String detail) {
        try {
            events.save(SubjectJourneyEvent.builder()
                    .userId(journey.getUserId())
                    .workspaceId(journey.getWorkspaceId())
                    .type(type)
                    .mode(journey.getMode() == null ? null : journey.getMode().name())
                    .phase(journey.getPhase() == null ? null : journey.getPhase().name())
                    .detail(detail == null ? null : (detail.length() > 300 ? detail.substring(0, 300) : detail))
                    .createdAt(OffsetDateTime.now(clock))
                    .build());
        } catch (RuntimeException ex) {
            log.debug("Journal du parcours ignoré (best-effort) : {}", ex.getMessage());
        }
    }
}
