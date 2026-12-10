package fr.claudegateway.atelier.sujets;

import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Predicate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;

import fr.claudegateway.atelier.InvalidArchiveException;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceService;
import fr.claudegateway.atelier.live.HostTurnActivity;
import fr.claudegateway.runner.exec.RunnerTargets;
import fr.claudegateway.runner.host.HostProjectExistsException;
import fr.claudegateway.runner.host.InvalidProjectPathException;

/**
 * <b>Exécute les outils de gestion des sujets</b> (F-292 / SF-292-02) au terminal du poste.
 *
 * <p><b>Isolation</b> : tout part du terminal <b>possédé</b> du tour ({@code workspace}, issu de
 * {@code requireOwned}) ; les sujets visés sont résolus parmi ceux de <b>son</b> poste et de <b>son</b> compte —
 * jamais par un identifiant seul. Un sujet d'un autre poste ou d'un autre compte est « introuvable ».</p>
 *
 * <p><b>Confirmation</b> : supprimer passe par {@link Confirmer} (la porte « Autoriser / Refuser » de la boucle) ;
 * un refus ou un silence ne change rien.</p>
 */
@Component
public class SubjectToolExecutor {

    private static final Logger log = LoggerFactory.getLogger(SubjectToolExecutor.class);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.FRENCH);

    /** La porte de confirmation de la boucle : vrai si l'utilisateur a autorisé ce geste. */
    @FunctionalInterface
    public interface Confirmer {
        boolean confirm(String detail);
    }

    /** Issue d'un outil, rendue au modèle. */
    public record Outcome(boolean error, String content) {
        static Outcome ok(String content) {
            return new Outcome(false, content);
        }

        static Outcome fail(String content) {
            return new Outcome(true, content);
        }
    }

    private final SubjectToolCatalog catalog;
    private final WorkspaceService workspaces;
    private final SubjectFolderOps folders;
    private HostTurnActivity activity;

    public SubjectToolExecutor(SubjectToolCatalog catalog, WorkspaceService workspaces, SubjectFolderOps folders) {
        this.catalog = catalog;
        this.workspaces = workspaces;
        this.folders = folders;
    }

    /** L'activité des tours (un sujet occupé ne se renomme ni ne se supprime) ; absente = non vérifiée. */
    @Autowired(required = false)
    public void setActivity(HostTurnActivity activity) {
        this.activity = activity;
    }

    /**
     * Exécute {@code tool} depuis le terminal {@code terminal}.
     *
     * @param confirmer la porte de confirmation ; {@code null} = aucune confirmation possible (refus des gestes
     *                  destructeurs)
     */
    public Outcome execute(UUID userId, Workspace terminal, String tool, JsonNode input, Confirmer confirmer) {
        if (!catalog.isOpenFor(userId, terminal)) {
            return Outcome.fail(tool + " n'existe qu'au terminal du poste : réponds sans lui.");
        }
        try {
            return switch (tool) {
                case SubjectToolCatalog.DELETE -> delete(userId, terminal, input, confirmer);
                case SubjectToolCatalog.RESTORE -> restore(userId, terminal, input);
                case SubjectToolCatalog.RENAME -> rename(userId, terminal, input);
                case SubjectToolCatalog.SCOPE -> scope(userId, terminal, input);
                default -> Outcome.fail("Outil inconnu : " + tool + ".");
            };
        } catch (InvalidArchiveException | InvalidProjectPathException ex) {
            return Outcome.fail(ex.getMessage() + " Rien n'a changé.");
        } catch (HostProjectExistsException ex) {
            return Outcome.fail(ex.getMessage() + " Rien n'a changé.");
        } catch (RuntimeException ex) {
            log.warn("Gestion de sujet non aboutie ({}) : {}", tool, ex.getClass().getSimpleName());
            return Outcome.fail("Le geste n'a pas pu aboutir (erreur interne) : rien n'a changé. Réessaie plus tard.");
        }
    }

    // ------------------------------------------------------------------ gestes

    private Outcome delete(UUID userId, Workspace terminal, JsonNode input, Confirmer confirmer) {
        Resolved found = resolve(userId, terminal, text(input, "sujet"), false);
        if (found.subject() == null) {
            return Outcome.fail(found.message());
        }
        Workspace subject = found.subject();
        if (busy(userId, subject)) {
            return Outcome.fail("Le sujet « " + subject.getName() + " » travaille en ce moment (un tour ou une routine "
                    + "y tourne) : réessaie quand il aura fini. Rien n'a changé.");
        }
        String path = pathOf(subject);
        String detail = "Mettre le sujet « " + subject.getName() + " » à la corbeille : il disparaît de la liste, "
                + "restaurable " + WorkspaceService.TRASH_RETENTION_DAYS + " jours avec sa conversation, ses attentes "
                + "et ses chantiers. Le dossier « " + path + " » du poste n'est pas touché.";
        if (confirmer == null || !confirmer.confirm(detail)) {
            return Outcome.fail("Suppression non autorisée par l'utilisateur : le sujet « " + subject.getName()
                    + " » est intact.");
        }
        Workspace trashed = workspaces.trash(userId, subject.getId());
        String until = trashed.getArchivedAt().plusDays(WorkspaceService.TRASH_RETENTION_DAYS).format(DAY);
        return Outcome.ok("Sujet « " + subject.getName() + " » mis à la corbeille : il n'apparaît plus dans la liste. "
                + "Restaurable avec restaurer_sujet jusqu'au " + until + ", puis effacé définitivement. Son dossier « "
                + path + " » reste sur le poste : s'il doit disparaître aussi, l'utilisateur le supprime lui-même "
                + "(dis-le-lui, ne le supprime pas).");
    }

    private Outcome restore(UUID userId, Workspace terminal, JsonNode input) {
        Resolved found = resolve(userId, terminal, text(input, "sujet"), true);
        if (found.subject() == null) {
            return Outcome.fail(found.message());
        }
        Workspace restored = workspaces.restore(userId, found.subject().getId());
        return Outcome.ok("Sujet « " + restored.getName() + " » restauré : il est de retour dans la liste (dossier « "
                + pathOf(restored) + " »), avec sa conversation, ses attentes et ses chantiers.");
    }

    private Outcome rename(UUID userId, Workspace terminal, JsonNode input) {
        Resolved found = resolve(userId, terminal, text(input, "sujet"), false);
        if (found.subject() == null) {
            return Outcome.fail(found.message());
        }
        Workspace subject = found.subject();
        String name = text(input, "nom");
        if (name == null || name.isBlank()) {
            return Outcome.fail("Donne le nouveau nom (paramètre « nom »).");
        }
        name = name.strip();
        boolean withFolder = input == null || !input.hasNonNull("dossier") || input.path("dossier").asBoolean(true);
        if (!withFolder) {
            Workspace renamed = workspaces.renameSubject(userId, subject.getId(), name, null);
            return Outcome.ok("Sujet renommé « " + renamed.getName() + " » (étiquette seulement : le dossier « "
                    + pathOf(renamed) + " » du poste garde son nom).");
        }
        if (SubjectFolderOps.safePath(name).isEmpty() || name.contains("/") || name.contains("\\")) {
            return Outcome.fail("Nom inexploitable pour un dossier : un nom simple (lettres, chiffres, espaces, point, "
                    + "tiret, souligné), sans « / » ni caractère spécial. Rien n'a changé.");
        }
        if (busy(userId, subject)) {
            return Outcome.fail("Le sujet « " + subject.getName() + " » travaille en ce moment : son dossier ne se "
                    + "renomme pas sous ses pieds. Réessaie quand il aura fini. Rien n'a changé.");
        }
        String from = pathOf(subject);
        int slash = from.lastIndexOf('/');
        String to = (slash < 0 ? "" : from.substring(0, slash + 1)) + name;
        if (to.equals(from)) {
            Workspace renamed = workspaces.renameSubject(userId, subject.getId(), name, null);
            return Outcome.ok("Sujet renommé « " + renamed.getName() + " » (le dossier porte déjà ce nom).");
        }
        for (Workspace live : workspaces.listByHost(userId, terminal.getHostId())) {
            if (to.equals(pathOf(live))) {
                return Outcome.fail("Le sujet « " + live.getName() + " » occupe déjà le dossier « " + to + " » : rien "
                        + "n'a changé. Pour réunir les deux, c'est une fusion.");
            }
        }
        SubjectFolderOps.Outcome moved = folders.move(userId, RunnerTargets.of(terminal), from, to);
        switch (moved) {
            case TARGET_EXISTS:
                return Outcome.fail("Un dossier « " + to + " » existe déjà sur le poste : rien n'a été renommé ni "
                        + "écrasé. Choisis un autre nom, renomme l'étiquette seule (dossier=false), ou range le "
                        + "contenu à la main.");
            case UNREACHABLE:
                return Outcome.fail("Le poste ne répond pas : le dossier n'a pas pu être renommé, rien n'a changé. "
                        + "Réessaie quand le poste sera connecté, ou renomme l'étiquette seule (dossier=false).");
            case FAILED:
                return Outcome.fail("Le poste a refusé de renommer le dossier « " + from + " » : rien n'a changé.");
            default:
                break;
        }
        Workspace renamed;
        try {
            renamed = workspaces.renameSubject(userId, subject.getId(), name, to);
        } catch (RuntimeException ex) {
            if (moved == SubjectFolderOps.Outcome.DONE) {
                // Le dossier a bougé mais le sujet n'a pas suivi : on remet le dossier en place, jamais d'écart muet.
                folders.move(userId, RunnerTargets.of(terminal), to, from);
            }
            throw ex;
        }
        return Outcome.ok("Sujet renommé « " + renamed.getName() + " » : "
                + (moved == SubjectFolderOps.Outcome.DONE ? "son dossier est désormais « " + to + " » sur le poste"
                        : "aucun dossier « " + from + " » n'existait sur le poste ; le sujet pointe désormais sur « "
                                + to + " »")
                + ". Conversation, attentes et chantiers suivent. Les fichiers qui citent encore « " + from
                + " » (scripts, cartes) ne sont pas réécrits : signale-les à l'utilisateur si tu en connais.");
    }

    private Outcome scope(UUID userId, Workspace terminal, JsonNode input) {
        Resolved found = resolve(userId, terminal, text(input, "sujet"), false);
        if (found.subject() == null) {
            return Outcome.fail(found.message());
        }
        Workspace updated = workspaces.setScope(userId, found.subject().getId(), text(input, "perimetre"));
        return Outcome.ok(updated.getScopeDescription() == null
                ? "Périmètre du sujet « " + updated.getName() + " » effacé."
                : "Périmètre du sujet « " + updated.getName() + " » : « " + updated.getScopeDescription() + " ». "
                        + "Mets à jour STATE.md / PLAN-ACTION.md du sujet s'ils le décrivent.");
    }

    // ------------------------------------------------------------------ résolution

    /** Le sujet désigné, ou un message qui dit pourquoi et ce qui existe. */
    record Resolved(Workspace subject, String message) {
    }

    /**
     * Résout {@code ref} parmi les sujets du poste du terminal (vivants, ou de la corbeille si {@code trash}) : par
     * identifiant, puis nom ou dossier exact (casse ignorée). Jamais hors du poste ni du compte.
     */
    Resolved resolve(UUID userId, Workspace terminal, String ref, boolean trash) {
        if (ref == null || ref.isBlank()) {
            return new Resolved(null, "Donne le sujet visé (paramètre « sujet » : son nom ou son id).");
        }
        String wanted = ref.strip();
        List<Workspace> pool = trash ? workspaces.trashOfHost(userId, terminal.getHostId())
                : workspaces.listByHost(userId, terminal.getHostId());
        List<Workspace> mine = pool.stream()
                .filter(w -> userId.equals(w.getUserId()) && terminal.getHostId().equals(w.getHostId()))
                .filter(w -> !w.isHostTerminal() && !w.isTeamsTerminal() && !w.isJarvisReleve())
                .toList();
        UUID id = parseUuid(wanted);
        List<Workspace> matches = id != null ? match(mine, w -> id.equals(w.getId()))
                : match(mine, w -> wanted.equalsIgnoreCase(w.getName()) || wanted.equalsIgnoreCase(pathOf(w)));
        if (matches.size() == 1) {
            return new Resolved(matches.get(0), null);
        }
        if (matches.size() > 1) {
            return new Resolved(null, "« " + wanted + " » désigne plusieurs sujets : " + names(matches)
                    + ". Passe l'id.");
        }
        return new Resolved(null, (trash ? "Aucun sujet « " + wanted + " » dans la corbeille de ce poste. "
                : "Aucun sujet « " + wanted + " » sur ce poste. ")
                + (mine.isEmpty() ? (trash ? "La corbeille est vide." : "")
                        : (trash ? "Dans la corbeille : " : "Sujets : ") + names(mine) + "."));
    }

    private static List<Workspace> match(List<Workspace> pool, Predicate<Workspace> test) {
        return pool.stream().filter(test).toList();
    }

    private static String names(List<Workspace> list) {
        List<String> out = new ArrayList<>();
        for (Workspace w : list.subList(0, Math.min(12, list.size()))) {
            out.add("« " + w.getName() + " » (" + w.getId() + ")");
        }
        return String.join(", ", out) + (list.size() > 12 ? ", …" : "");
    }

    private boolean busy(UUID userId, Workspace subject) {
        return activity != null && activity.subjectBusy(userId, subject.getId());
    }

    static String pathOf(Workspace w) {
        return w.getProjectPath() == null ? "" : w.getProjectPath();
    }

    private static String text(JsonNode input, String field) {
        if (input == null || !input.hasNonNull(field)) {
            return null;
        }
        return input.path(field).asText();
    }

    private static UUID parseUuid(String raw) {
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
