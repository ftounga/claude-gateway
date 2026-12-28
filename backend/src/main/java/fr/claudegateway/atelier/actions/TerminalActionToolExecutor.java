package fr.claudegateway.atelier.actions;

import java.util.Locale;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;

import fr.claudegateway.atelier.Workspace;

/**
 * <b>Exécute {@code record_blocker}</b> (F-154 / SF-154-02) : inscrit dans le terminal l'action que
 * l'utilisateur seul peut faire.
 *
 * <p>La garde est posée <b>avant</b>, par la boucle : cet exécuteur ne décide de rien. Le
 * {@code userId} et le {@code workspace} viennent <b>du tour</b> — aucun identifiant n'est lu dans
 * les paramètres de l'outil, jamais.</p>
 *
 * <p>Toute erreur est un <b>résultat d'outil en erreur</b>, pas une exception : un blocage mal
 * énoncé ne doit pas tuer le tour dans lequel il a été rencontré.</p>
 */
@Component
public class TerminalActionToolExecutor {

    private static final Logger log = LoggerFactory.getLogger(TerminalActionToolExecutor.class);

    private final TerminalActionService service;

    /** Le chantier du tour (F-227) : la règle vit dans le service, partagée avec l'ajout à la main (SF-227-03). */
    Integer chantierOfTurn(UUID userId, Workspace workspace) {
        return service.chantierOfTurn(userId, workspace);
    }

    public TerminalActionToolExecutor(TerminalActionService service) {
        this.service = service;
    }

    /** La liste des attentes (F-175 / SF-175-08) ; absente = {@code read_blockers} le dit. */
    private TerminalActionTurnNote turnNote;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setTurnNote(TerminalActionTurnNote turnNote) {
        this.turnNote = turnNote;
    }

    /**
     * <b>Lit les attentes ouvertes en toutes lettres</b> (F-175 / SF-175-08) : une seule, ou la liste par pages. Ne
     * change rien. La portée vient du terminal possédé, jamais de l'appel.
     */
    public Outcome read(UUID userId, Workspace workspace, JsonNode input) {
        String scope = text(input, "scope").toUpperCase(Locale.ROOT);
        if (!scope.isEmpty() && !scope.equals("TERMINAL") && !scope.equals("POSTE")) {
            return Outcome.error("scope vaut TERMINAL ou POSTE.");
        }
        int from = 1;
        if (input != null && input.hasNonNull("from")) {
            from = input.get("from").asInt(0);
            if (from < 1) {
                return Outcome.error("from est le rang de la première attente à rendre : 1 ou plus.");
            }
        }
        if (turnNote == null) {
            return Outcome.error("La liste des attentes ne peut pas être lue ici.");
        }
        String key = text(input, "key");
        String id = text(input, "id");
        try {
            if (!key.isEmpty() || !id.isEmpty()) {
                return new Outcome(service.resolveForAgent(userId, workspace, key, id).map(turnNote::readOne)
                        .orElseGet(() -> unknown(id.isEmpty() ? key : id)), false, null);
            }
            return new Outcome(turnNote.readAll(userId, workspace, scope.equals("POSTE"), from), false, null);
        } catch (RuntimeException e) {
            log.warn("Lecture des attentes impossible", e);
            return Outcome.error("Les attentes n'ont pas pu être lues. Réessaie une fois, puis dis-le à l'utilisateur.");
        }
    }

    /**
     * Inscrit le blocage décrit par l'appel.
     *
     * @param userId    propriétaire du terminal (celui du tour)
     * @param workspace terminal du tour, déjà vérifié comme possédé
     * @param input     paramètres de l'outil
     */
    public Outcome execute(UUID userId, Workspace workspace, JsonNode input) {
        return record(userId, workspace, input);
    }

    /**
     * <b>Propose de fermer</b> l'attente dont l'utilisateur vient de parler (F-175 / SF-175-02 —
     * évolution de F-154 / SF-154-04, qui fermait d'autorité).
     *
     * <p>L'attente reste ouverte : l'utilisateur voit la proposition et répond [Confirmer] ou
     * [Pas encore]. Rien ne sort de sa liste sans son geste.</p>
     */
    public Outcome close(UUID userId, Workspace workspace, JsonNode input) {
        return close(userId, workspace, input, fr.claudegateway.atelier.journey.JourneyToolExecutor.TurnContext.UNKNOWN);
    }

    /**
     * Même chose, avec ce que le tour sait de l'utilisateur (F-261 / SF-261-01) : avec {@code user_words} cités et
     * vérifiés dans ce qu'il a écrit pendant ce tour, l'attente est <b>fermée</b> (comme [Clore]) ; sans, la
     * fermeture est <b>proposée</b> comme avant. Une citation qui ne vaut pas est refusée : rien ne change.
     */
    public Outcome close(UUID userId, Workspace workspace, JsonNode input,
                         fr.claudegateway.atelier.journey.JourneyToolExecutor.TurnContext turn) {
        String key = text(input, "key");
        String id = text(input, "id");
        if (key.isEmpty() && id.isEmpty()) {
            return Outcome.error("key (ou id) est requise : celle que montre la liste des attentes.");
        }
        boolean cancelled = input != null && input.hasNonNull("cancelled")
                && input.get("cancelled").asBoolean(false);
        String words = text(input, "user_words");
        if (!words.isEmpty()) {
            return closeOnUserWords(userId, workspace, key, id, words, text(input, "reason"), cancelled, turn);
        }
        try {
            TerminalActionService.AgentChange change = service.proposeClose(
                    userId, workspace, key, id, text(input, "reason"), cancelled);
            return new Outcome(proposalMessage(change, key.isEmpty() ? id : key, cancelled), false,
                    change.action(), change.outcome() == TerminalActionService.AgentChangeOutcome.PROPOSED
                            ? AttenteBlock.of(change.action(), AttenteBlock.PROPOSED, null) : null);
        } catch (InvalidTerminalActionException e) {
            return Outcome.error(e.getMessage());
        } catch (RuntimeException e) {
            log.warn("Proposition de fermeture d'une attente impossible", e);
            return Outcome.error("La fermeture n'a pas pu être proposée. Dis-le à l'utilisateur dans ta "
                    + "réponse plutôt que de réessayer.");
        }
    }

    private Outcome closeOnUserWords(UUID userId, Workspace workspace, String key, String id, String words,
                                     String reason, boolean cancelled,
                                     fr.claudegateway.atelier.journey.JourneyToolExecutor.TurnContext turn) {
        String refusal = fr.claudegateway.atelier.journey.JourneyToolExecutor.writtenRefusal(words, turn,
                "Une course autonome (ou une routine) ne ferme jamais une attente : personne n'y écrit. Propose la "
                        + "fermeture sans user_words ; l'utilisateur confirmera.",
                "propose la fermeture sans user_words");
        if (refusal != null) {
            return Outcome.error(refusal);
        }
        try {
            TerminalActionService.AgentChange change = service.closeOnUserWords(userId, workspace, key, id,
                    reason.isEmpty() ? words : reason, cancelled);
            String ref = key.isEmpty() ? id : key;
            return switch (change.outcome()) {
                case CLOSED -> new Outcome("Attente " + (cancelled ? "ANNULÉE" : "FERMÉE")
                        + " sur la demande écrite de l'utilisateur : « " + change.action().getDescription() + " ». "
                        + "C'est fait, comme sur un clic [Clore] ; dis-le-lui en une phrase.", false, change.action(),
                        AttenteBlock.of(change.action(), AttenteBlock.CLOSED, null));
                case ALREADY_CLOSED -> new Outcome("Cette attente était déjà fermée : « "
                        + change.action().getDescription() + " ». Rien n'a changé.", false, change.action());
                case UNKNOWN -> new Outcome(unknown(ref), false, null);
                default -> new Outcome("Rien n'a changé.", false, change.action());
            };
        } catch (InvalidTerminalActionException e) {
            return Outcome.error(e.getMessage());
        } catch (RuntimeException e) {
            log.warn("Fermeture écrite d'une attente impossible", e);
            return Outcome.error("L'attente n'a pas pu être fermée. Dis-le à l'utilisateur dans ta réponse plutôt "
                    + "que de réessayer.");
        }
    }

    /**
     * <b>Fait avancer une attente</b> entre « À faire » et « Demandé » (F-175 / SF-175-02) — après
     * avoir envoyé la demande, ou quand l'utilisateur dit qu'il faut la refaire.
     */
    public Outcome update(UUID userId, Workspace workspace, JsonNode input) {
        String key = text(input, "key");
        String id = text(input, "id");
        if (key.isEmpty() && id.isEmpty()) {
            return Outcome.error("key (ou id) est requise : celle que montre la liste des attentes.");
        }
        TerminalActionStatus status;
        try {
            status = TerminalActionStatus.valueOf(text(input, "status").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return Outcome.error("status vaut A_FAIRE ou DEMANDE.");
        }
        TerminalActionService.Qualification qualification;
        try {
            qualification = TerminalActionService.Qualification.parse(text(input, "categorie"), text(input, "qui"));
        } catch (InvalidTerminalActionException e) {
            return Outcome.error(e.getMessage());
        }
        try {
            java.time.LocalDate due = TerminalActionService.parseDue(text(input, "due_date"));
            TerminalActionService.AgentChange change = service.agentUpdate(userId, workspace, key, id,
                    status, text(input, "requested_to"), text(input, "channel"), qualification);
            if (due != null && change.outcome() == TerminalActionService.AgentChangeOutcome.CHANGED) {
                service.applyDue(change.action(), due); // F-180 / SF-180-06
            }
            boolean requested = change.outcome() == TerminalActionService.AgentChangeOutcome.CHANGED
                    && change.action().getStatus() == TerminalActionStatus.DEMANDE;
            return new Outcome(updateMessage(change, key.isEmpty() ? id : key), false, change.action(),
                    requested ? AttenteBlock.of(change.action(), AttenteBlock.REQUESTED, null) : null);
        } catch (InvalidTerminalActionException e) {
            return Outcome.error(e.getMessage());
        } catch (RuntimeException e) {
            log.warn("Mise à jour d'une attente impossible", e);
            return Outcome.error("L'attente n'a pas pu être mise à jour. Dis-le à l'utilisateur dans ta "
                    + "réponse plutôt que de réessayer.");
        }
    }

    /** Ce que l'agent lit après une proposition de fermeture. */
    private static String proposalMessage(TerminalActionService.AgentChange change, String ref,
                                          boolean cancelled) {
        return switch (change.outcome()) {
            case PROPOSED -> "Fermeture PROPOSÉE à l'utilisateur" + (cancelled ? " (n'avait pas lieu d'être)" : "")
                    + " : « " + change.action().getDescription() + " ». Elle reste OUVERTE tant qu'il n'a pas "
                    + "confirmé ; il voit [Confirmer] [Pas encore]. Ne dis pas qu'elle est fermée.";
            case ALREADY_CLOSED -> "Cette attente était déjà fermée : « "
                    + change.action().getDescription() + " ». Rien n'a changé.";
            case UNKNOWN -> unknown(ref);
            case CHANGED, CLOSED -> "Rien n'a changé.";
        };
    }

    /** Ce que l'agent lit après un changement d'état. */
    private static String updateMessage(TerminalActionService.AgentChange change, String ref) {
        return switch (change.outcome()) {
            case CHANGED -> change.action().getStatus() == TerminalActionStatus.DEMANDE
                    ? "Attente passée à « Demandé » : « " + change.action().getDescription() + " »"
                            + requestedSuffix(change.action()) + ". On attend la réponse ; ne redemande pas."
                    : "Attente revenue à « À faire » : « " + change.action().getDescription() + " ».";
            case ALREADY_CLOSED -> "Cette attente est fermée : « " + change.action().getDescription()
                    + " ». Rien n'a changé ; si le blocage revient, dis-le à l'utilisateur.";
            case UNKNOWN -> unknown(ref);
            case PROPOSED, CLOSED -> "Rien n'a changé.";
        };
    }

    private static String unknown(String ref) {
        return "Aucune attente de ce terminal ni de son poste ne répond à « " + ref + " ». "
                + "N'insiste pas : reprends la clé ou l'id exactement tels que la liste des attentes les montre.";
    }


    private Outcome record(UUID userId, Workspace workspace, JsonNode input) {
        String description = text(input, "description");
        if (description.isEmpty()) {
            return Outcome.error("description est requise : ce que l'utilisateur doit faire, "
                    + "à l'impératif.");
        }

        TerminalActionKind kind;
        try {
            String raw = text(input, "kind");
            kind = raw.isEmpty()
                    ? TerminalActionKind.ACTION
                    : TerminalActionKind.valueOf(raw.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return Outcome.error("kind vaut ACTION ou MESSAGE.");
        }
        TerminalActionService.Qualification qualification;
        try {
            qualification = TerminalActionService.Qualification.parse(text(input, "categorie"), text(input, "qui"));
        } catch (InvalidTerminalActionException e) {
            return Outcome.error(e.getMessage());
        }

        try {
            java.time.LocalDate due = TerminalActionService.parseDue(text(input, "due_date"));
            TerminalActionService.Recording recording = service.record(userId, workspace.getId(), null,
                    description, text(input, "blocks"), text(input, "person"), kind,
                    text(input, "key"), qualification);
            if (due != null && recording.action() != null && recording.action().isOpen()) {
                service.applyDue(recording.action(), due); // F-180 / SF-180-06
            }
            if (recording.outcome() == TerminalActionService.RecordingOutcome.RECORDED && recording.action() != null) {
                service.applyChantier(recording.action(), chantierOfTurn(userId, workspace)); // F-227 / SF-227-01
            }
            return new Outcome(message(recording), false, recording.action(), cardOf(recording));
        } catch (InvalidTerminalActionException e) {
            return Outcome.error(e.getMessage());
        } catch (RuntimeException e) {
            // Base indisponible, contention sur la clé unique : le tour continue, sans l'action.
            log.warn("Inscription d'une action de terminal impossible", e);
            return Outcome.error("L'action n'a pas pu être inscrite. Dis-le à l'utilisateur dans ta "
                    + "réponse plutôt que de réessayer.");
        }
    }

    /** Ce que l'agent lit — et qui doit suffire à décider s'il en reparle ou non. */
    private static String message(TerminalActionService.Recording recording) {
        if (recording.outcome() == TerminalActionService.RecordingOutcome.ALREADY_OBTAINED) {
            return obtainedMessage(recording.acces());
        }
        String what = "« " + recording.action().getDescription() + " »";
        String body = switch (recording.outcome()) {
            case RECORDED -> "Action inscrite dans le terminal : " + what
                    + ". L'utilisateur la verra dans son menu. Continue ton tour : fais tout ce qui "
                    + "ne dépend pas de ce blocage, puis dis ce qui reste suspendu à lui.";
            case ALREADY_OPEN -> "Cette action attend déjà dans le terminal : " + what
                    + ". N'en inscris pas une seconde et n'en refais pas la demande.";
            case ALREADY_REQUESTED -> "C'est DÉJÀ DEMANDÉ : " + what + requestedSuffix(recording.action())
                    + ". N'en inscris pas une seconde et ne redemande pas : on attend la réponse. "
                    + "Si l'attente dure, propose une relance à l'utilisateur.";
            case REFUSED_BY_USER -> "L'utilisateur a ANNULÉ cette action : " + what
                    + ". Ne la redemande pas. Contourne le blocage, ou explique clairement ce qui "
                    + "restera impossible sans elle.";
            case ALREADY_DONE -> "Cette action a déjà été faite" + doneOn(recording.action()) + " : " + what
                    + ". Si le blocage persiste, c'est qu'il a une autre cause — cherche-la.";
            case ALREADY_OBTAINED -> obtainedMessage(recording.acces());
        };
        return recognition(recording) + body + waitingSince(recording);
    }

    /**
     * F-175 / SF-175-03 — dire <b>comment</b> l'attente a été reconnue : ailleurs sur le poste, ou par
     * le sens. Sans cela, l'agent croirait à une coïncidence de mots et réinscrirait autrement.
     */
    static String recognition(TerminalActionService.Recording recording) {
        return switch (recording.match()) {
            case KEY_ON_HOST -> "DÉJÀ SUR LE POSTE (même clé, née dans un autre terminal). Je n'en ai pas "
                    + "inscrit d'autre. ";
            case MEANING -> "UNE ATTENTE QUI DIT LA MÊME CHOSE existe déjà sur le poste. Je n'en ai pas "
                    + "inscrit d'autre. ";
            default -> "";
        };
    }

    /** « (déjà obtenu le 02/10) » — la date de fermeture d'une attente faite (F-180 / SF-180-04). */
    static String doneOn(TerminalAction action) {
        if (action == null || action.getClosedAt() == null) {
            return "";
        }
        return " (déjà obtenu le " + action.getClosedAt()
                .format(java.time.format.DateTimeFormatter.ofPattern("dd/MM")) + ")";
    }

    /**
     * Ce que l'agent lit quand l'accès est au registre (F-180 / SF-180-04) : rien n'est inscrit. Le registre
     * ne contient aucun secret — l'agent n'y trouvera jamais de quoi s'authentifier, seulement que c'est acquis.
     */
    static String obtainedMessage(AccesObtenu acces) {
        if (acces == null) {
            return "Cet accès est déjà au registre. Je n'ai rien inscrit.";
        }
        var day = java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy");
        StringBuilder out = new StringBuilder("DÉJÀ OBTENU le ").append(acces.getObtainedAt().format(day));
        if (acces.getExpiresAt() != null) {
            out.append(" (expire le ").append(acces.getExpiresAt().format(day)).append(")");
        }
        out.append(" : « ").append(acces.getSystem());
        if (acces.getAccount() != null) {
            out.append(" · compte ").append(acces.getAccount());
        }
        out.append(" »");
        if (acces.getGrantedBy() != null) {
            out.append(", donné par ").append(acces.getGrantedBy());
        }
        return out.append(". Je n'ai PAS inscrit d'attente : ne le redemande pas. Si c'est un AUTRE accès (autre "
                + "environnement, autre compte), dis-le précisément dans la description.").toString();
    }

    /** « En attente depuis 4 j. » — pour une attente reconnue encore ouverte. */
    static String waitingSince(TerminalActionService.Recording recording) {
        if (recording.outcome() != TerminalActionService.RecordingOutcome.ALREADY_OPEN
                && recording.outcome() != TerminalActionService.RecordingOutcome.ALREADY_REQUESTED) {
            return "";
        }
        TerminalAction action = recording.action();
        java.time.OffsetDateTime since = action.getRequestedAt() != null
                ? action.getRequestedAt() : action.getCreatedAt();
        if (since == null) {
            return "";
        }
        long days = java.time.Duration.between(since, java.time.OffsetDateTime.now()).toDays();
        return days <= 0 ? " En attente depuis aujourd'hui." : " En attente depuis " + days + " j.";
    }

    /** « — demandé à Zahi le 30/09 par Teams » : ce qui évite de redemander. */
    static String requestedSuffix(TerminalAction action) {
        StringBuilder out = new StringBuilder();
        if (action.getRequestedTo() != null) {
            out.append(" — demandé à ").append(action.getRequestedTo());
        } else {
            out.append(" — demandé");
        }
        if (action.getRequestedAt() != null) {
            out.append(" le ").append(action.getRequestedAt()
                    .format(java.time.format.DateTimeFormatter.ofPattern("dd/MM")));
        }
        if (action.getChannel() != null) {
            out.append(" par ").append(action.getChannel());
        }
        return out.toString();
    }

    private static String text(JsonNode input, String field) {
        if (input == null || !input.hasNonNull(field)) {
            return "";
        }
        return input.get(field).asText("").strip();
    }

    /** Le résultat rendu à la boucle : le texte lu par l'agent, l'erreur, et l'action concernée. */
    public record Outcome(String content, boolean error, TerminalAction action, AttenteBlock card) {

        public Outcome(String content, boolean error, TerminalAction action) {
            this(content, error, action, null);
        }

        static Outcome error(String message) {
            return new Outcome(message, true, null, null);
        }
    }

    /**
     * La carte du fil pour une inscription (F-175 / SF-175-05) : « Ajouté à tes attentes » quand c'est
     * neuf, « Déjà demandé / déjà là » quand une attente ouverte a été reconnue. Rien pour une attente
     * annulée ou faite : le texte de l'outil suffit, une carte y ferait croire à une attente vivante.
     */
    static AttenteBlock cardOf(TerminalActionService.Recording recording) {
        return switch (recording.outcome()) {
            case RECORDED -> AttenteBlock.of(recording.action(), AttenteBlock.ADDED, null);
            case ALREADY_OPEN, ALREADY_REQUESTED ->
                    AttenteBlock.of(recording.action(), AttenteBlock.ALREADY, recording.match().name());
            case REFUSED_BY_USER, ALREADY_DONE, ALREADY_OBTAINED -> null;
        };
    }
}
