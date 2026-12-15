package fr.claudegateway.teamsuia;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import fr.claudegateway.atelier.AtelierMessage;
import fr.claudegateway.atelier.AtelierMessageRepository;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceService;
import fr.claudegateway.atelier.sends.MessageBlockSend;
import fr.claudegateway.atelier.sends.MessageBlocks;

/**
 * <b>« Déposer dans Teams »</b> un message prêt à envoyer (F-303 / SF-303-01) — un <b>brouillon</b>, jamais un envoi.
 *
 * <p>Le texte, le destinataire et les mentions sont lus <b>dans la réponse persistée</b> (repère
 * {@code (messageId, blockIndex)} de F-211), jamais reçus de l'écran. Le premier nom de la ligne « À : » est le
 * destinataire (sa conversation est ouverte) ; tous les noms sont mentionnés (au plus 3). Le texte part <b>brut</b> :
 * Teams n'interprète pas le Markdown collé (mesure F-303, point 1c).</p>
 *
 * <p>Isolation : le sujet par {@link WorkspaceService#requireOwned} (404 d'abord), le message sous
 * {@code (workspace_id, user_id)}, le poste par {@link TeamsUiaService}.</p>
 */
@Service
public class TeamsUiaDepositService {

    static final int MAX_MENTIONS = 3;
    static final String NO_HOST = "Ce sujet n'est rattaché à aucun poste : rien ne peut être déposé dans Teams.";
    static final String NOT_FOUND = "Message introuvable.";
    static final String NOT_A_MESSAGE = "Seuls les blocs « message » se déposent dans Teams.";
    static final String NO_RECIPIENT = "Ce message n'a pas de destinataire : ajoutez une ligne « À : Prénom Nom » en"
            + " tête du bloc, ou copiez-le.";

    /** Une conversation proposée quand le destinataire est ambigu ou introuvable. */
    public record Candidate(String label, String type, String aid) {
    }

    /** Une mention : insérée (vérifiée dans la zone de saisie) ou à ajouter à la main. */
    public record Mention(String name, boolean resolved, String reason) {
    }

    /**
     * Ce que l'écran montre.
     *
     * @param status       {@code DEPOSITED} (brouillon dans la zone de saisie) ou {@code CHOOSE} (rien n'a bougé)
     * @param conversation la conversation où le brouillon attend
     * @param message      la phrase à montrer
     */
    public record DepositResult(String status, String recipient, String conversation, List<Candidate> candidates,
            List<Mention> mentions, String message) {
    }

    private static final Pattern SPLIT = Pattern.compile("\\s*(?:[,;]|\\bet\\b|\\band\\b)\\s*");
    private static final Pattern LINK = Pattern.compile("\\[([^\\]]+)\\]\\(([^)\\s]+)\\)");
    private static final Pattern STRONG = Pattern.compile("(\\*\\*|__)(\\S(?:.*?\\S)?)\\1");
    private static final Pattern EM = Pattern.compile("(?<![\\w*])\\*(\\S(?:[^*\\n]*?\\S)?)\\*(?![\\w*])");
    private static final Pattern STRIKE = Pattern.compile("~~(\\S(?:.*?\\S)?)~~");
    private static final Pattern CODE = Pattern.compile("`([^`\\n]+)`");
    private static final Pattern STAR_BULLET = Pattern.compile("(?m)^(\\s*)[*+]\\s+");

    private final WorkspaceService workspaces;
    private final AtelierMessageRepository messages;
    private final TeamsUiaService teamsUia;
    private final ObjectMapper mapper;

    public TeamsUiaDepositService(WorkspaceService workspaces, AtelierMessageRepository messages,
            TeamsUiaService teamsUia, ObjectMapper mapper) {
        this.workspaces = workspaces;
        this.messages = messages;
        this.teamsUia = teamsUia;
        this.mapper = mapper;
    }

    /** Vrai si le bouton peut s'afficher dans ce sujet (poste prêt, runner capable). */
    public boolean available(UUID userId, UUID workspaceId) {
        Workspace workspace = workspaces.requireOwned(userId, workspaceId);
        if (workspace.getHostId() == null) {
            return false;
        }
        try {
            return teamsUia.canDeposit(userId, workspace.getHostId());
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * Dépose le {@code blockIndex}-ième bloc mail/message de la réponse dans Teams.
     *
     * @param aid   conversation choisie par l'utilisateur (après {@code CHOOSE}), ou {@code null}
     * @param label son libellé, avec {@code aid}
     * @throws TeamsUiaCollectionNotFoundException sujet ou message d'autrui, ou inconnu (404)
     * @throws TeamsUiaException                    bloc non déposable, poste, runner, Teams (409, message lisible)
     */
    public DepositResult deposit(UUID userId, UUID workspaceId, UUID messageId, int blockIndex, String aid,
            String label) {
        Workspace workspace = workspaces.requireOwned(userId, workspaceId); // 404 — TOUJOURS en premier
        AtelierMessage message = messages.findByWorkspaceIdAndUserIdAndIdIn(workspaceId, userId, List.of(messageId))
                .stream().filter(m -> "ASSISTANT".equals(m.getRole())).findFirst()
                .orElseThrow(() -> new TeamsUiaCollectionNotFoundException(NOT_FOUND));
        List<MessageBlocks.Block> blocks = MessageBlocks.parse(message.getContent());
        if (blockIndex < 0 || blockIndex >= blocks.size()) {
            throw new TeamsUiaCollectionNotFoundException(NOT_FOUND);
        }
        MessageBlocks.Block block = blocks.get(blockIndex);
        if (block.kind() != MessageBlockSend.Kind.MESSAGE) {
            throw new TeamsUiaException("not_a_message", NOT_A_MESSAGE);
        }
        List<String> names = names(block.recipient());
        if (names.isEmpty()) {
            throw new TeamsUiaException("no_recipient", NO_RECIPIENT);
        }
        if (workspace.getHostId() == null) {
            throw new TeamsUiaException("no_host", NO_HOST);
        }
        ObjectNode input = mapper.createObjectNode();
        input.put("recipient", names.get(0));
        boolean chosen = aid != null && !aid.isBlank() && label != null && !label.isBlank();
        if (chosen) {
            input.put("aid", aid.strip());
            input.put("label", label.strip());
        }
        input.put("text", plain(block.body()));
        ArrayNode mentions = input.putArray("mentions");
        names.stream().limit(MAX_MENTIONS).forEach(name -> mentions.addObject().put("name", name));
        JsonNode out = teamsUia.deposit(userId, workspace.getHostId(), input);
        return resultOf(out, names.get(0));
    }

    private static DepositResult resultOf(JsonNode out, String recipient) {
        if ("choose".equals(out.path("status").asText())) {
            List<Candidate> candidates = new ArrayList<>();
            out.path("candidates").forEach(c -> candidates.add(new Candidate(c.path("label").asText(""),
                    c.path("type").asText(""), c.path("aid").asText(""))));
            // SF-303-03 : une personne absente de la liste est cherchée dans l'annuaire par le runner ; un « choose »
            // vide ne reste donc que pour un groupe ou un canal, qu'il faut avoir ouvert une fois dans Teams.
            String message;
            if (candidates.isEmpty()) {
                message = "Aucune conversation Teams ne correspond à « " + recipient + " ». Ouvrez la conversation"
                        + " dans Teams une fois, puis réessayez.";
            } else if ("directory".equals(out.path("source").asText())) {
                message = "Plusieurs personnes de l'annuaire Teams correspondent à « " + recipient
                        + " » : choisissez la bonne.";
            } else {
                message = "Plusieurs conversations correspondent à « " + recipient + " » : choisissez-la.";
            }
            return new DepositResult("CHOOSE", recipient, null, List.copyOf(candidates), List.of(), message);
        }
        List<Mention> mentions = new ArrayList<>();
        out.path("mentions").forEach(m -> mentions.add(new Mention(m.path("name").asText(""),
                m.path("resolved").asBoolean(false), m.path("reason").isNull() ? null : m.path("reason").asText(null))));
        String conversation = out.path("conversation").asText(recipient);
        StringBuilder message = new StringBuilder("Déposé dans la conversation « ").append(conversation)
                .append(" » : relisez et appuyez sur Entrée dans Teams.");
        for (Mention m : mentions) {
            if (!m.resolved()) {
                message.append(" @").append(m.name()).append(" non résolue, à ajouter à la main.");
            }
        }
        return new DepositResult("DEPOSITED", recipient, conversation, List.of(), List.copyOf(mentions),
                message.toString());
    }

    /** « Monica Dupont, Paul Martin et Léa » ⇒ trois noms, sans « @ », sans parenthèses, sans doublon. */
    static List<String> names(String recipient) {
        if (recipient == null || recipient.isBlank()) {
            return List.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String part : SPLIT.split(recipient)) {
            String name = part.replaceAll("\\([^)]*\\)", " ").replace("@", " ").replaceAll("\\s+", " ").strip();
            if (name.length() >= 2) {
                out.add(name);
            }
        }
        return List.copyOf(out);
    }

    /** Le corps en texte brut : marques de gras, d'italique, de code et liens Markdown ôtés ; puces « - ». */
    static String plain(String body) {
        if (body == null) {
            return "";
        }
        String t = body.replace("\r\n", "\n");
        t = LINK.matcher(t).replaceAll("$1 ($2)");
        t = STRONG.matcher(t).replaceAll("$2");
        t = STRIKE.matcher(t).replaceAll("$1");
        t = STAR_BULLET.matcher(t).replaceAll("$1- ");
        t = EM.matcher(t).replaceAll("$1");
        t = CODE.matcher(t).replaceAll("$1");
        return t.strip();
    }
}
