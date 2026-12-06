package fr.claudegateway.atelier.dto;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import fr.claudegateway.atelier.AtelierMessage;
import fr.claudegateway.atelier.deposit.AtelierAttachedFile;
import fr.claudegateway.quota.TurnCostView;

/**
 * Vue d'un message Atelier exposée au client (F-28 / SF-28-02).
 *
 * <p>{@code terminal} porte la transcription d'un tour du mode Terminal (F-30 SF-30-09) : commandes,
 * sorties et coût. {@code null} pour les tours du mode Assistant — champ <b>additif</b>, un client
 * qui l'ignore se comporte comme avant.</p>
 *
 * <p>{@code files} porte les <b>pièces jointes</b> effectivement envoyées avec ce message (F-169 /
 * SF-169-02) : chemin + taille, jamais le binaire. Vide pour un message sans pièce jointe — champ
 * <b>additif</b>, un client d'avant SF-169-03 l'ignore et se comporte comme avant.</p>
 */
public record AtelierMessageResponse(UUID id, String role, String content, OffsetDateTime createdAt,
        JsonNode terminal, List<AttachedFile> files, Integer chantier, String via, String brain, LinkView link,
        Boolean continuation, fr.claudegateway.teamsuia.TeamsUiaCard teams) {

    /** Compatibilité des appels d'avant F-285 / SF-285-01 : message sans carte Teams. */
    public AtelierMessageResponse(UUID id, String role, String content, OffsetDateTime createdAt, JsonNode terminal,
            List<AttachedFile> files, Integer chantier, String via, String brain, LinkView link, Boolean continuation) {
        this(id, role, content, createdAt, terminal, files, chantier, via, brain, link, continuation, null);
    }

    /**
     * F-285 / SF-285-01 — la même vue, avec la <b>carte Teams</b> du message (rendu seul ; {@code content} reste le
     * texte envoyé). {@code null} ⇒ aucune carte (champ absent du JSON d'un client qui l'ignore).
     */
    public AtelierMessageResponse withTeams(fr.claudegateway.teamsuia.TeamsUiaCard card) {
        return card == null ? this : new AtelierMessageResponse(id, role, content, createdAt, terminal, files,
                chantier, via, brain, link, continuation, card);
    }

    /** Compatibilité des appels d'avant F-282 / SF-282-04 : message non marqué « suite ». */
    public AtelierMessageResponse(UUID id, String role, String content, OffsetDateTime createdAt, JsonNode terminal,
            List<AttachedFile> files, Integer chantier, String via, String brain, LinkView link) {
        this(id, role, content, createdAt, terminal, files, chantier, via, brain, link, null);
    }

    /** Compatibilité des appels d'avant F-235 : sans {@code brain}. */
    public AtelierMessageResponse(UUID id, String role, String content, OffsetDateTime createdAt, JsonNode terminal,
            List<AttachedFile> files, Integer chantier, String via) {
        this(id, role, content, createdAt, terminal, files, chantier, via, null, null);
    }

    /** Compatibilité des appels d'avant F-245 / SF-245-03 : sans ligne-lien. */
    public AtelierMessageResponse(UUID id, String role, String content, OffsetDateTime createdAt, JsonNode terminal,
            List<AttachedFile> files, Integer chantier, String via, String brain) {
        this(id, role, content, createdAt, terminal, files, chantier, via, brain, null);
    }

    /**
     * F-245 / SF-245-03 (D5) — la cible d'une ligne-lien du fil Jarvis : le sujet, le chantier (ou {@code null}), la
     * réponse d'Opus (une fois le tour fini) et l'état ({@code EN_COURS}, {@code FAIT}, {@code ECHEC}). Champ
     * <b>additif</b>, absent ({@code null}) pour tout autre message.
     */
    public record LinkView(UUID workspaceId, Integer chantier, UUID messageId, String status) {
        static LinkView of(AtelierMessage message) {
            return message.isLink() ? new LinkView(message.getRefWorkspaceId(), message.getRefChantierNumber(),
                    message.getRefMessageId(), message.getLinkStatus()) : null;
        }
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * Une pièce jointe rendue dans la bulle (F-169 / SF-169-02) : le chemin où l'agent l'a lue et sa
     * taille en octets. Le binaire ne repasse jamais par le message.
     */
    public record AttachedFile(String path, long size) {
        static AttachedFile of(AtelierAttachedFile file) {
            return new AttachedFile(file.path(), file.size());
        }
    }

    public static AtelierMessageResponse from(AtelierMessage message) {
        return from(message, null);
    }

    /**
     * Même vue, en décidant du <b>coût</b> (F-133 / SF-133-02).
     *
     * <p>Le relevé est stocké avec le coût du tour <b>en dollars</b>. Ce champ ne doit jamais
     * partir tel quel : il est remplacé par un montant en euros pour l'administrateur, et
     * <b>retiré</b> pour tout le monde d'autre. Le masquer côté écran ne suffirait pas — il
     * resterait lisible dans le flux réseau.</p>
     *
     * @param costView décideur d'affichage, ou {@code null} pour retirer le coût sans condition
     */
    public static AtelierMessageResponse from(AtelierMessage message, TurnCostView costView) {
        return from(message, costView, List.of());
    }

    /**
     * Même vue, en portant les <b>pièces jointes</b> du message (F-169 / SF-169-02) rendues au
     * rechargement. {@code attached} vide ⇒ {@code files} vide, comportement d'avant SF-169-02.
     */
    public static AtelierMessageResponse from(AtelierMessage message, TurnCostView costView,
            List<AtelierAttachedFile> attached) {
        List<AttachedFile> files = attached == null ? List.of()
                : attached.stream().map(AttachedFile::of).toList();
        return new AtelierMessageResponse(message.getId(), message.getRole(), message.getContent(),
                message.getCreatedAt(),
                withCost(parseTranscript(message.getTerminalJson()), costView), files,
                message.getChantierNumber(), message.getVia(), message.getBrain(), LinkView.of(message),
                // F-282 / SF-282-04 : la mention « suite » ; absente (null) pour un message non marqué.
                Boolean.TRUE.equals(message.getContinuation()) ? Boolean.TRUE : null);
    }

    /**
     * Remplace {@code costUsd} par {@code costEur} quand l'appelant y a droit, et le retire sinon.
     * Un relevé sans coût (tous ceux d'avant F-133) traverse inchangé.
     */
    private static JsonNode withCost(JsonNode transcript, TurnCostView costView) {
        if (transcript == null || !transcript.isObject() || !transcript.hasNonNull("costUsd")) {
            return transcript;
        }
        ObjectNode node = (ObjectNode) transcript;
        String label = costView == null ? null : costView.labelFor(node.get("costUsd").decimalValue());
        node.remove("costUsd");
        if (label != null) {
            node.put("costEur", label);
        }
        return node;
    }

    /**
     * Relit la transcription stockée. Une donnée illisible (ancienne, tronquée) rend le tour
     * <b>sans</b> transcription plutôt que de casser tout l'historique : un défaut d'affichage ne doit
     * jamais empêcher de relire sa conversation.
     */
    private static JsonNode parseTranscript(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return MAPPER.readTree(json);
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            return null;
        }
    }
}
