package fr.claudegateway.atelier.measure;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import fr.claudegateway.agent.AgentTool;

/**
 * <b>Les empreintes de la consigne système et des outils envoyés</b> (F-305 / SF-305-01). Le fournisseur lie chaque
 * bloc de raisonnement à {@code system} + {@code tools} + messages ; l'empreinte du ruban (F-229) ne voit que les
 * messages. Ces deux hachages disent si la consigne ou les outils ont changé d'un tour à l'autre — sur tous les
 * canaux, Bedrock compris, où le diagnostic du fournisseur n'existe pas.
 *
 * <p><b>Aucun contenu</b> : SHA-256 tronqué à 16 caractères hexadécimaux, comme l'empreinte du ruban.</p>
 */
public final class PrefixHashes {

    private static final ObjectMapper CANONICAL = new ObjectMapper()
            .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
    private static final char SEP = '\u0001';

    private PrefixHashes() {
    }

    /** Empreinte de la consigne système telle qu'envoyée ; {@code null} vaut la chaîne vide. */
    public static String system(String system) {
        return hash(system == null ? "" : system);
    }

    /**
     * Empreinte de la liste d'outils envoyée : nom, description et schéma de chaque outil, dans l'ordre d'envoi (le
     * schéma sérialisé clés triées : deux cartes égales donnent la même empreinte). {@code null} vaut la liste vide.
     */
    public static String tools(List<AgentTool> tools) {
        StringBuilder canonical = new StringBuilder();
        if (tools != null) {
            for (AgentTool tool : tools) {
                if (tool == null) {
                    continue;
                }
                canonical.append(tool.name()).append(SEP).append(tool.description()).append(SEP)
                        .append(schema(tool.inputSchema())).append('\u0002');
            }
        }
        return hash(canonical.toString());
    }

    private static String schema(Map<String, Object> schema) {
        if (schema == null) {
            return "";
        }
        try {
            return CANONICAL.writeValueAsString(new TreeMap<>(schema));
        } catch (JsonProcessingException | RuntimeException ex) {
            return String.valueOf(schema);
        }
    }

    static String hash(String canonical) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes).substring(0, RibbonFingerprint.HASH_CHARS);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 indisponible", ex);
        }
    }
}
