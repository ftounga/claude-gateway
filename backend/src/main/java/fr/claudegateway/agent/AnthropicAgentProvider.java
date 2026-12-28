package fr.claudegateway.agent;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import fr.claudegateway.ai.AIProviderException;
import fr.claudegateway.ai.AIProviderUnavailableException;
import fr.claudegateway.ai.AnthropicProperties;

/**
 * Implémentation Anthropic de {@link AiAgentProvider} (F-28) : relaie un tour à {@code POST /v1/messages}
 * avec {@code tools} + {@code system}, et traduit la réponse (blocs {@code text}/{@code tool_use},
 * {@code stop_reason}, {@code usage}) en {@link AgentTurn}. Le plafond de sortie est celui de l'agent
 * ({@code agent-max-tokens}), pas celui du chat : écrire un fichier consomme la sortie du modèle.
 *
 * <p><b>Cache de prompt</b> (F-39 / SF-39-01) : le préfixe stable de la requête — outils, consigne
 * système, historique déjà envoyé — porte des marqueurs {@code cache_control}. Sans eux, chaque
 * itération d'un tour renvoie tout au tarif plein et le volume facturé croît en N².</p>
 *
 * <p><b>Raisonnement</b> (F-39 / SF-39-10) : le tour peut demander un raisonnement <b>adaptatif</b>
 * ({@code thinking}) et un niveau d'<b>effort</b> ({@code output_config}). Les blocs de raisonnement
 * rendus par le fournisseur sont <b>signés</b> : ils remontent dans {@link AgentTurn#reasoning()} et
 * sont réémis tels quels quand l'appelant les replace dans le message assistant.</p>
 *
 * <p><b>Tenue longue</b> (F-39 / SF-39-11) : l'appel porte un délai HTTP propre à l'agent, et les
 * deux refus <b>temporaires</b> du fournisseur ({@code 429}, {@code 529}) sont rejoués selon
 * {@link AgentRetryPolicy}. Le corps est calculé <b>une fois</b> : un réessai rejoue l'appel, il ne
 * le reconstruit pas.</p>
 *
 * <p>Le mapping fournisseur est confiné ici ; le domaine reste neutre. La clé n'est jamais
 * journalisée.</p>
 */
// F-277 / SF-277-02 : @Fallback — l'injection par interface reçoit l'aiguillage Anthropic/Bedrock ; ce bean reste
// injectable par son type concret (l'aiguillage le détient) et sert à l'identique quand Anthropic répond.
@Component
@org.springframework.context.annotation.Fallback
public class AnthropicAgentProvider implements AiAgentProvider {

    private static final Logger log = LoggerFactory.getLogger(AnthropicAgentProvider.class);

    /**
     * Outils <b>exécutés par le fournisseur</b> — recherche et lecture web (F-39 / SF-39-20).
     *
     * <p>Provider-First : Claude sait chercher sur le web, et le fait chez lui. Il n'y a donc ni
     * boucle à écrire, ni requête sortante à émettre depuis la gateway, ni résultat à exécuter :
     * les réponses arrivent dans le même message, sous forme de blocs de résultat. Ne pas les
     * déclarer revenait à priver l'agent d'une capacité qu'il possède déjà — et il le disait :
     * « je n'ai pas accès au réseau ».</p>
     *
     * <p>Déclarés <b>en fin</b> de liste et <b>toujours identiques</b> : le préfixe caché
     * (SF-39-01) reste stable d'un tour à l'autre.</p>
     */
    private static final List<Map<String, Object>> SERVER_TOOLS = List.of(
            Map.of("type", "web_search_20260209", "name", "web_search"),
            Map.of("type", "web_fetch_20260209", "name", "web_fetch"));

    /**
     * Marqueur de cache posé sur le dernier bloc d'un segment stable (F-39 / SF-39-01), porté en
     * <b>TTL 1 heure</b> (F-130 / SF-130-01) au lieu des 5 minutes par défaut.
     *
     * <p>Les tours du poste sont <b>espacés dans la journée</b> : un cache 5 minutes expire entre
     * deux tours, si bien qu'on re-paie la <b>création</b> du cache (2× le tarif d'entrée en 1 h,
     * 1,25× en 5 min) au lieu de la <b>lecture</b> (0,1× le tarif d'entrée) — l'écart le plus lourd
     * sur le poste de dépense principal (le contexte renvoyé à chaque tour). Le TTL 1 h garde
     * l'entrée vivante à travers les pauses.</p>
     *
     * <p><b>Impact qualité strictement nul</b> : mêmes octets, même préfixe, même contexte vu par le
     * modèle — seule la facturation change (cache-read au lieu de cache-creation). Le champ
     * {@code ttl} est <b>GA</b> : aucun en-tête beta n'est requis (l'ancien
     * {@code extended-cache-ttl-2025-04-11} n'a plus cours). Il reste celui des outils, de la consigne et
     * des conversations aux appels espacés.</p>
     */
    private static final Map<String, Object> CACHE_CONTROL = Map.of("type", "ephemeral", "ttl", "1h");
    /**
     * Marqueur <b>court</b> (5 minutes, la durée par défaut du fournisseur : aucun {@code ttl} écrit, forme acceptée
     * par tous les modèles et par Bedrock) — F-315 / SF-315-01. Réservé aux <b>messages</b> d'une conversation aux
     * appels rapprochés ({@link AgentCallShape#closeCalls()}) : l'écriture y coûte 1,25× l'entrée au lieu de 2×, et
     * chaque lecture relance les 5 minutes. Le fournisseur exige que les durées longues <b>précèdent</b> les courtes :
     * outils puis consigne (1 h) sont rendus avant les messages, l'ordre est donc tenu par construction.
     */
    private static final Map<String, Object> SHORT_CACHE_CONTROL = Map.of("type", "ephemeral");
    /** L'absence de ventilation des écritures courtes n'est signalée qu'une fois par processus (SF-315-01). */
    private static final java.util.concurrent.atomic.AtomicBoolean MISSING_BREAKDOWN_LOGGED =
            new java.util.concurrent.atomic.AtomicBoolean();
    /**
     * Modèles qui <b>refusent</b> {@code thinking: {type: "disabled"}} et n'acceptent l'extinction que sous la forme
     * {@code between_tools} (F-235 / SF-235-01, D2 — relevé de la référence fournisseur, novembre 2026). Les autres
     * reçoivent {@code disabled}. Ce savoir reste ici : le domaine demande « éteint », jamais une forme d'API.
     */
    private static final java.util.Set<String> BETWEEN_TOOLS_MODELS = java.util.Set.of("claude-sonnet-5-5");
    /**
     * Modèles dont la réflexion <b>ne s'éteint pas</b> (F-262 / SF-262-01) : {@code disabled} comme {@code between_tools}
     * y rendent un 400 à tout niveau d'effort (« "thinking.type.disabled" is not supported for this model. Use
     * "thinking.type.adaptive" and "output_config.effort" »). « Éteint » s'y traduit par <b>aucun</b> champ
     * {@code thinking} (réflexion adaptative implicite) et l'effort demandé, qui la borne.
     */
    private static final java.util.Set<String> ALWAYS_THINKING_MODELS = java.util.Set.of("claude-opus-5-5",
            "claude-fable-5", "claude-fable-5-1", "claude-fable-5-2", "claude-mythos-5", "claude-mythos-5-1",
            "claude-mythos-5-2");
    /**
     * Types MIME qu'Anthropic « voit » nativement (F-121 / SF-121-15) : les quatre formats d'image
     * de l'API {@code /v1/messages} et le PDF. Provider-First : c'est le fournisseur qui déclare ce
     * qu'il sait voir, la gateway ne pose un bloc média que pour ces types.
     */
    private static final java.util.Set<String> SUPPORTED_MEDIA_TYPES = java.util.Set.of(
            "image/png", "image/jpeg", "image/gif", "image/webp", "application/pdf");
    /** Stratégie d'édition de contexte du fournisseur (F-39 / SF-39-12). */
    private static final String CLEAR_TOOL_USES_EDIT = "clear_tool_uses_20250919";
    /** En-tête beta exigé par l'édition de contexte (F-39 / SF-39-12). */
    private static final String CONTEXT_MANAGEMENT_BETA = "context-management-2025-06-27";
    /**
     * Effort transmis <b>par message</b> (F-134 / SF-134-05) : change le niveau de réflexion en
     * cours de conversation <b>sans invalider le cache</b>, là où le réglage à la racine le vide
     * entièrement. Vérifié sur la clé de production contre {@code claude-opus-5} avant d'être posé.
     */
    private static final String PER_MESSAGE_EFFORT_BETA = "mid-conversation-output-config-2026-07-01";
    /**
     * Repli côté serveur sur refus de filtre, forme {@code "default"} (F-172 / SF-172-02, D1) : le
     * fournisseur rejoue la requête sur le modèle qu'il recommande pour la catégorie du refus. La
     * forme tableau (autre en-tête) n'est pas employée — l'associer à cet en-tête serait un 400.
     */
    private static final String SERVER_FALLBACK_BETA = "server-side-fallback-2026-07-01";
    /** Valeur scalaire du repli : le fournisseur choisit la cible par catégorie de refus. */
    private static final String FALLBACKS_DEFAULT = "default";
    /**
     * Notes de progression lisibles (F-172 / SF-172-04) : sur les modèles récents, la narration
     * écrite entre deux outils arrive dans des blocs {@code thinking}, vides par défaut. Avec
     * {@code display: "updates"}, ces notes reviennent en clair et le raisonnement reste caché.
     */
    private static final String PROGRESS_UPDATES_BETA = "thinking-display-updates-2026-08-18";
    /**
     * Sentinelle du fournisseur : dernier bloc d'une réponse coupée juste après un outil. Ce n'est
     * pas une narration du modèle, elle ne part ni à l'écran ni dans le texte du tour.
     */
    static final String INTERRUPTED_SENTINEL =
            "This part of the response was interrupted before it finished.";
    /**
     * Contrôle de liaison du raisonnement (F-172 / SF-172-05, D5) : un bloc de raisonnement dont
     * l'historique a changé depuis sa production est ÉCARTÉ au lieu de faire échouer l'appel (400
     * « bound to a different conversation »), et chaque bloc écarté est rapporté.
     */
    private static final String BINDING_CONTROLS_BETA = "thinking-binding-controls-2026-08-01";
    /** Niveaux d'effort qui appellent le plafond de sortie relevé (SF-172-05). */
    private static final java.util.Set<String> ESCALATED_EFFORTS = java.util.Set.of("xhigh", "max");
    /**
     * Distance du marqueur intermédiaire à la fin de la conversation (F-134 / SF-134-02).
     *
     * <p>Quinze, et non vingt : le fournisseur remonte <b>au plus vingt positions</b> depuis un
     * marqueur, et cette marge évite d'être juste à la limite. Le fournisseur n'accepte que
     * <b>quatre</b> marqueurs par requête — outils, consigne, intermédiaire, dernier : la limite
     * est atteinte, et un cinquième ferait échouer l'appel.</p>
     */
    private static final int INTERMEDIATE_MARKER_GAP = 15;
    /** Lecture des événements SSE et reconstruction de la réponse (F-116 / SF-116-01). */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /**
     * Attente d'un réessai. Séparée pour que les tests vérifient la <b>règle</b> sans dormir
     * réellement — le seul point de la boucle qui dépend du temps qui passe.
     */
    @FunctionalInterface
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    private final AnthropicProperties properties;
    private final AgentApiFeaturesProperties features;
    private final RestClient restClient;
    private final AgentRetryPolicy retryPolicy;
    private final Sleeper sleeper;
    /**
     * Horloge de la surveillance d'emballement (F-172 / SF-172-07), en millisecondes. Remplaçable par
     * les tests : c'est le seul point de la lecture du flux qui dépend du temps qui passe.
     */
    private java.util.function.LongSupplier clock = System::currentTimeMillis;
    /** Attente maximale entre deux contrôles du détecteur quand le flux se tait (SF-172-07). */
    private long watchTickMillis = 1_000L;

    /** Horloge et pas de contrôle de la surveillance d'emballement — tests seulement. */
    void useRunawayClock(java.util.function.LongSupplier clock, long tickMillis) {
        this.clock = clock;
        this.watchTickMillis = Math.max(1L, tickMillis);
    }

    /** Constructeur d'injection — désigné explicitement, la classe en ayant deux. */
    @Autowired
    public AnthropicAgentProvider(AnthropicProperties properties, AgentApiFeaturesProperties features,
            RestClient.Builder restClientBuilder) {
        this(properties, features, restClientBuilder, requestFactory(properties), Thread::sleep);
    }

    /** Variante de test aux capacités d'API par défaut (F-172). */
    AnthropicAgentProvider(AnthropicProperties properties, RestClient.Builder restClientBuilder,
            ClientHttpRequestFactory requestFactory, Sleeper sleeper) {
        this(properties, AgentApiFeaturesProperties.defaults(), restClientBuilder, requestFactory, sleeper);
    }

    /**
     * Variante de construction destinée aux tests.
     *
     * @param requestFactory fabrique HTTP à poser sur le client ; {@code null} conserve celle déjà
     *                       présente sur le {@code builder} — c'est ce qui permet à un serveur
     *                       simulé de rester en place
     * @param sleeper        attente d'un réessai
     */
    AnthropicAgentProvider(AnthropicProperties properties, AgentApiFeaturesProperties features,
            RestClient.Builder restClientBuilder, ClientHttpRequestFactory requestFactory, Sleeper sleeper) {
        this.properties = properties;
        this.features = features == null ? AgentApiFeaturesProperties.defaults() : features;
        RestClient.Builder builder = restClientBuilder.baseUrl(properties.baseUrl());
        if (requestFactory != null) {
            builder = builder.requestFactory(requestFactory);
        }
        this.restClient = builder.build();
        this.retryPolicy = new AgentRetryPolicy(properties.agentMaxAttempts());
        this.sleeper = sleeper;
    }

    /**
     * Délais de connexion et de lecture de la boucle d'agent (décision D-L6-1). Jusqu'à cette
     * subfeature, aucun délai n'était posé : un appel sans réponse bloquait le thread de la boucle
     * indéfiniment, le budget de tour n'étant vérifié qu'<b>entre</b> deux itérations.
     */
    private static ClientHttpRequestFactory requestFactory(AnthropicProperties properties) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        int millis = (int) Math.min(Integer.MAX_VALUE, properties.agentTimeout().toMillis());
        factory.setConnectTimeout(millis);
        factory.setReadTimeout(millis);
        return factory;
    }

    @Override
    public java.util.Set<String> supportedMediaTypes() {
        return SUPPORTED_MEDIA_TYPES;
    }

    @Override
    public AgentTurn nextTurn(AgentTurnRequest request) {
        return withRefusalRetry(request, this::nonStreamedAttempt);
    }

    /** Un appel complet, et le signal de refus qu'il a éventuellement porté (SF-172-08). */
    private Attempt nonStreamedAttempt(AgentTurnRequest request) {
        Prepared prepared = prepare(request);
        AgentTurn turn = callWithRetry(request.model(), prepared.contextEditing(),
                () -> toTurn(sendNonStreamed(prepared), prepared));
        return new Attempt(turn, prepared.refusal().get());
    }

    /**
     * Variante <b>streamée</b> (F-116 / SF-116-01) : consomme le flux SSE d'Anthropic
     * ({@code stream:true}), pousse les deltas de <b>texte</b> dans {@code textListener} au fil de
     * l'eau, puis reconstitue <b>le même</b> {@link AgentTurn} qu'un appel non streamé — via le même
     * {@code toTurn}, donc avec un comptage cache/usage et un raisonnement signé identiques.
     *
     * <p>Le corps est <b>celui du chemin non streamé</b> augmenté du seul {@code stream:true} : les
     * marqueurs {@code cache_control}, le raisonnement et le retry {@code 429/529} ne bougent pas. Un
     * refus du flux ou une coupure fait <b>replier</b> sur l'appel complet (décision D5) : le tour ne
     * meurt pas parce que le fournisseur n'a pas su streamer.</p>
     */
    @Override
    public AgentTurn nextTurn(AgentTurnRequest request, AgentTextListener textListener) {
        AgentTextListener sink = textListener == null ? AgentTextListener.NONE : textListener;
        return withRefusalRetry(request, r -> streamedAttempt(r, sink));
    }

    /** Un tour en flux (relance d'emballement comprise), et son signal de refus (SF-172-08). */
    private Attempt streamedAttempt(AgentTurnRequest request, AgentTextListener sink) {
        Prepared prepared = prepare(request);
        return new Attempt(streamedTurn(request, prepared, sink), prepared.refusal().get());
    }

    private AgentTurn streamedTurn(AgentTurnRequest request, Prepared prepared, AgentTextListener sink) {
        // Corps identique + `stream:true` : le préfixe caché et le retry restent ceux du non streamé.
        Map<String, Object> streamBody = new HashMap<>(prepared.body());
        streamBody.put("stream", true);
        // Plafond relevé en flux seulement (SF-172-05) : le repli non streamé garde le sien.
        streamBody.put("max_tokens", prepared.streamedMaxTokens());
        try {
            return streamOrFallback(request, prepared, streamBody, sink);
        } catch (RunawayCut first) {
            // Emballement (F-172 / SF-172-07) : raisonnement caché sans rien de visible au-delà du
            // seuil. L'appel coupé n'a produit ni texte, ni note, ni bloc d'outil — aucun tour n'en
            // est sorti, donc AUCUN outil n'a pu être exécuté. On relance le MÊME corps, une fois :
            // marqueurs de cache, raisonnement signé, effort et plafond inchangés.
            log.warn("Emballement du raisonnement : appel coupé puis relancé à l'identique (modèle={}, "
                    + "contexte_entrée={}, seuil={} jetons) — {}", request.model(), first.contextTokens(),
                    features.runawayTokens(), first.diagnostic());
            try {
                AgentTurn relaunched = streamOrFallback(request, prepared, streamBody, sink);
                return relaunched.withRunawayRelaunch(first.usage());
            } catch (RunawayCut second) {
                log.warn("Emballement du raisonnement : la relance s'est emballée aussi, abandon sans rien "
                        + "exécuter (modèle={}, contexte_entrée={}) — {}", request.model(),
                        second.contextTokens(), second.diagnostic());
                AgentTurn.ModelUsage a = first.usage();
                AgentTurn.ModelUsage b = second.usage();
                throw new AgentRunawayException("Le raisonnement du modèle s'est emballé deux fois.",
                        a.fullPriceInputTokens() + a.cacheReadTokens() + a.cacheWriteTokens()
                                + b.fullPriceInputTokens() + b.cacheReadTokens() + b.cacheWriteTokens(),
                        a.outputTokens() + b.outputTokens(), a.cacheReadTokens() + b.cacheReadTokens(),
                        a.cacheWriteTokens() + b.cacheWriteTokens(),
                        a.cacheWriteShortTokens() + b.cacheWriteShortTokens());
            }
        }
    }

    /**
     * Un appel en flux, avec le repli non streamé sur échec du flux (F-116 / SF-116-01, D5). Une
     * coupure d'emballement ({@link RunawayCut}) n'est pas un échec du flux : elle traverse.
     */
    private AgentTurn streamOrFallback(AgentTurnRequest request, Prepared prepared,
            Map<String, Object> streamBody, AgentTextListener sink) {
        try {
            return callWithRetry(request.model(), prepared.contextEditing(),
                    () -> streamTurn(prepared, streamBody, sink));
        } catch (StreamingFallbackException ex) {
            // Le fournisseur a refusé le flux, l'a coupé, ou l'a rendu illisible : on retombe
            // proprement sur l'appel complet. Un refus temporaire (429/529) épuisé, lui, n'atterrit
            // pas ici — il échoue comme un non streamé l'aurait fait, sans second appel inutile.
            log.warn("Streaming indisponible pour le tour (modèle={}, {}) : repli non streamé.",
                    request.model(), ex.getMessage());
            return callWithRetry(request.model(), prepared.contextEditing(),
                    () -> toTurn(sendNonStreamed(prepared), prepared));
        }
    }

    /** Ce qu'un refus dit du repli (F-172 / SF-172-08) : catégorie, modèle recommandé, repli tenté. */
    private record RefusalSignal(String category, String recommendedModel, boolean serverFellBack) {
    }

    /** Un appel au fournisseur : le tour, et le signal de refus s'il a été refusé. */
    private record Attempt(AgentTurn turn, RefusalSignal refusal) {
    }

    /** Catégories que le repli du fournisseur rejoue — et donc que la relance client rejoue aussi. */
    private static final java.util.Set<String> RETRIED_REFUSAL_CATEGORIES = java.util.Set.of("cyber", "frontier_llm");

    /**
     * Modèles qui acceptent une consigne d'effort <b>par message</b> (relevé fournisseur, novembre 2026).
     * Une relance vers un autre modèle (Opus 4.8) reçoit l'effort effectif à la racine à la place.
     */
    private static final java.util.Set<String> PER_MESSAGE_EFFORT_MODELS = java.util.Set.of(
            "claude-fable-5-1", "claude-mythos-5-1", "claude-opus-5-5", "claude-opus-5", "claude-sonnet-5-5",
            "claude-haiku-5-5");

    /**
     * Relance client sur un refus que le repli serveur n'a pas rattrapé (F-172 / SF-172-08). Plancher
     * documenté par le fournisseur : quand le modèle de repli est limité ou surchargé, la tentative de
     * repli n'est pas faite et le refus revient, avec {@code recommended_model} si une cible est connue.
     * Une seule relance ; refusée ou en échec, c'est le refus d'origine qui remonte, inchangé.
     */
    private AgentTurn withRefusalRetry(AgentTurnRequest request,
            java.util.function.Function<AgentTurnRequest, Attempt> call) {
        Attempt first = call.apply(request);
        String target = refusalRetryTarget(request.model(), first);
        if (target == null) {
            return first.turn();
        }
        String origin = first.refusal().recommendedModel() != null ? "recommended_model" : "configuration";
        log.info("Refus non replié par le serveur (catégorie={}) : relance client {} -> {} (cible : {}).",
                first.refusal().category(), request.model(), target, origin);
        Attempt second;
        try {
            second = call.apply(retryRequest(request, target));
        } catch (RuntimeException ex) {
            log.warn("Relance client sur refus en échec ({} -> {}, {}) : refus d'origine conservé.",
                    request.model(), target, ex.getClass().getSimpleName());
            return first.turn();
        }
        if (second.turn().refused()) {
            log.info("Relance client sur refus refusée aussi ({} -> {}, catégorie={}) : refus d'origine conservé.",
                    request.model(), target, second.turn().refusalCategory());
            return first.turn();
        }
        log.info("Relance client sur refus servie ({} -> {}, servi par {}).", request.model(), target,
                second.turn().servedModel() == null ? target : second.turn().servedModel());
        return withRefusedAttempt(second.turn(), first.turn());
    }

    /** Cible de la relance, ou {@code null} si ce refus ne se relance pas (SF-172-08). */
    private String refusalRetryTarget(String requestedModel, Attempt attempt) {
        RefusalSignal refusal = attempt.refusal();
        if (!attempt.turn().refused() || refusal == null || refusal.serverFellBack()
                || refusal.category() == null || !RETRIED_REFUSAL_CATEGORIES.contains(refusal.category())
                || !features.refusalRetryFor(requestedModel)) {
            return null;
        }
        String target = refusal.recommendedModel() != null && !refusal.recommendedModel().equals(requestedModel)
                ? refusal.recommendedModel()
                : features.refusalRetryModel();
        return target.equals(requestedModel) ? null : target;
    }

    /**
     * La même requête domaine, pour un autre modèle (SF-172-08) : elle repasse par {@link #prepare},
     * donc les capacités par modèle s'appliquent d'elles-mêmes. Deux ajustements seulement : les
     * consignes d'effort par message sont repliées à la racine si la cible ne les connaît pas, et le
     * raisonnement est demandé explicitement (Opus 4.8 sans {@code thinking} ne raisonne pas, quand
     * le modèle refusé raisonnait toujours) — sauf requête explicitement sans raisonnement.
     */
    private static AgentTurnRequest retryRequest(AgentTurnRequest request, String target) {
        List<AgentMessage> messages = request.messages();
        String effort = request.reasoning().effort();
        if (!PER_MESSAGE_EFFORT_MODELS.contains(target)) {
            List<AgentMessage> kept = new ArrayList<>(messages.size());
            for (AgentMessage message : messages) {
                if (message.isEffortDirective()) {
                    effort = message.effort();
                } else {
                    kept.add(message);
                }
            }
            messages = kept;
        }
        AgentReasoning reasoning = request.reasoning().disabled()
                ? request.reasoning()
                : new AgentReasoning(true, effort);
        return new AgentTurnRequest(target, request.system(), messages, request.tools(), request.apiKey(),
                reasoning, request.contextPolicy(), request.mode(), request.shape(), request.previousResponseId(),
                request.systemCacheSplit());
    }

    /**
     * Le tour servi par la relance, augmenté de l'usage de la tentative refusée (SF-172-08) : la part
     * refusée garde son modèle, la relance le sien ; les totaux sont la somme.
     */
    private static AgentTurn withRefusedAttempt(AgentTurn served, AgentTurn refused) {
        List<AgentTurn.ModelUsage> parts = new ArrayList<>(refused.usageByModel());
        parts.addAll(served.usageByModel());
        return new AgentTurn(served.text(), served.toolCalls(), served.finished(),
                served.inputTokens() + refused.inputTokens(), served.outputTokens() + refused.outputTokens(),
                served.truncated(), served.reasoning(), served.cacheReadTokens() + refused.cacheReadTokens(),
                served.cacheWriteTokens() + refused.cacheWriteTokens(),
                served.webSearchRequests() + refused.webSearchRequests(), false, null, served.servedModel(), parts,
                served.narration(), served.droppedThinkingBlocks(), served.paused(), served.contextEdited(),
                served.runawayRelaunches(), served.diagnostics());
    }

    /** Corps de requête prêt à partir, calculé <b>une fois</b> et partagé streamé/non streamé. */
    private record Prepared(String apiKey, Map<String, Object> body, boolean contextEditing,
            boolean perMessageEffort, List<String> extraBetas, String model, boolean progressUpdates,
            int streamedMaxTokens, boolean reasoningActive,
            java.util.concurrent.atomic.AtomicReference<RefusalSignal> refusal) {

        Prepared(String apiKey, Map<String, Object> body, boolean contextEditing, boolean perMessageEffort,
                List<String> extraBetas, String model, boolean progressUpdates, int streamedMaxTokens,
                boolean reasoningActive) {
            this(apiKey, body, contextEditing, perMessageEffort, extraBetas, model, progressUpdates,
                    streamedMaxTokens, reasoningActive, new java.util.concurrent.atomic.AtomicReference<>());
        }

        /** Vrai si un marqueur court a été posé sur les messages (F-315 / SF-315-01). */
        boolean shortMessageCache() {
            return body.get("messages") instanceof List<?> messages && messages.stream()
                    .filter(Map.class::isInstance).map(m -> ((Map<?, ?>) m).get("content"))
                    .filter(List.class::isInstance).flatMap(c -> ((List<?>) c).stream())
                    .anyMatch(b -> b instanceof Map<?, ?> block
                            && SHORT_CACHE_CONTROL.equals(block.get("cache_control")));
        }
    }

    /**
     * Construit le corps de requête (décision D-L6-6) : identique quel que soit le mode d'appel, pour
     * que le streaming n'altère ni le cache, ni le raisonnement signé, ni le retry.
     */
    private Prepared prepare(AgentTurnRequest request) {
        String apiKey = resolveApiKey(request.apiKey());
        if (apiKey == null || apiKey.isBlank()) {
            throw new AIProviderUnavailableException("Le fournisseur IA n'est pas configuré.");
        }

        Map<String, Object> body = new HashMap<>();
        body.put("model", request.model());
        AgentCallShape shape = request.shape();
        body.put("max_tokens", shape.maxTokens() != null ? shape.maxTokens() : properties.agentMaxTokens());
        // F-315 / SF-315-01 : outils et consigne en 1 h ; messages en 5 min quand les appels se suivent de près.
        body.put("messages", toApiMessages(request.messages(), shape.cacheLastMessage(),
                shape.closeCalls() && features.shortMessageCache() ? SHORT_CACHE_CONTROL : CACHE_CONTROL));
        if (StringUtils.hasText(request.system())) {
            // Forme « liste de blocs » : seule forme qui accepte un `cache_control`. Le contenu est
            // inchangé. L'ordre de rendu du fournisseur étant tools -> system -> messages, ce
            // marqueur couvre AUSSI les définitions d'outils qui précèdent (SF-39-01, D1).
            body.put("system", systemBlocks(request.system(), request.systemCacheSplit()));
        }
        if (request.tools() != null && !request.tools().isEmpty()) {
            // F-301 / SF-301-01 : consigne en deux blocs => le repère de sa partie commune couvre déjà les outils qui
            // la précèdent ; celui des outils est retiré pour rester à 4 repères au plus (limite du fournisseur).
            body.put("tools", toApiTools(request.tools(), shape,
                    !StringUtils.hasText(request.system()) || request.systemCacheSplit() <= 0));
        }
        applyReasoning(body, request.reasoning());
        // F-276 / SF-276-01 : le diagnostic de cache du fournisseur, relayé — chaque appel le demande
        // (l'empreinte n'est gardée que pour les requêtes qui le portent), chaîné à la réponse précédente
        // de la conversation quand elle est connue. Ne bloque ni ne facture rien.
        if (features.cacheDiagnosticsEnabled()) {
            Map<String, Object> diagnostics = new HashMap<>();
            diagnostics.put("previous_message_id", request.previousResponseId());
            body.put("diagnostics", diagnostics);
        }
        if (request.reasoning().disabled()) {
            // F-235 / SF-235-01 (D2) : raisonnement éteint — un appel court où chaque dixième de seconde compte.
            // Aucune des capacités ci-dessous (repli serveur, notes de progression, liaison du raisonnement,
            // effort implicite) ne s'applique : elles supposent un raisonnement actif.
            // F-262 / SF-262-01 : la forme d'extinction dépend du modèle ; sur ceux qui n'en acceptent aucune, rien.
            if (BETWEEN_TOOLS_MODELS.contains(request.model())) {
                body.put("thinking", Map.of("type", "between_tools"));
            } else if (!ALWAYS_THINKING_MODELS.contains(request.model())) {
                body.put("thinking", Map.of("type", "disabled"));
            }
            boolean contextEditingOff = applyContextPolicy(body, request.contextPolicy());
            return new Prepared(apiKey, body, contextEditingOff, false, List.of(), request.model(), false,
                    shape.maxTokens() != null ? shape.maxTokens() : streamedMaxTokens(request), false);
        }
        boolean contextEditing = applyContextPolicy(body, request.contextPolicy());
        // L'en-tête n'est posé QUE si une consigne d'effort voyage réellement dans la conversation :
        // annoncer une bêta qu'on n'utilise pas, c'est s'exposer à son retrait sans raison.
        boolean perMessageEffort = request.messages().stream()
                .anyMatch(AgentMessage::isEffortDirective);
        List<String> extraBetas = new ArrayList<>(1);
        // Repli côté serveur (F-172 / SF-172-02, D1) : relayé, pas réécrit. Seulement vers les
        // modèles qui le connaissent — les autres reçoivent une requête strictement inchangée.
        if (features.fallbacksFor(request.model())) {
            body.put("fallbacks", FALLBACKS_DEFAULT);
            extraBetas.add(SERVER_FALLBACK_BETA);
        }
        // Narration entre outils (F-172 / SF-172-04) : demandée aux seuls modèles qui l'écrivent en
        // blocs de raisonnement. Le raisonnement y est toujours actif ; l'écrire explicitement ne
        // change rien, et porte l'option d'affichage.
        boolean progressUpdates = features.progressUpdatesFor(request.model());
        if (progressUpdates) {
            body.put("thinking", Map.of("type", "adaptive", "display", "updates"));
            extraBetas.add(PROGRESS_UPDATES_BETA);
        }
        // Effort explicite (F-172 / SF-172-05) : sur un modèle dont le défaut fournisseur n'est pas
        // `high`, un appel qui n'en précise aucun (synthèse, compaction, Radar…) baisserait son
        // raisonnement sans que rien ne le dise. On pose le défaut configuré, et le raisonnement
        // adaptatif qui va avec.
        if (features.explicitEffortFor(request.model()) && !body.containsKey("output_config")) {
            body.put("output_config", Map.of("effort", features.defaultEffort()));
            body.putIfAbsent("thinking", Map.of("type", "adaptive"));
        }
        // Liaison du raisonnement à la conversation (D5) : écarter plutôt qu'échouer, et compter.
        if (features.bindingControlsFor(request.model())) {
            Object current = body.get("thinking");
            Map<String, Object> thinking = current instanceof Map<?, ?> map
                    ? new HashMap<>(castThinking(map))
                    : new HashMap<>(Map.of("type", "adaptive"));
            thinking.put("block_binding", Map.of("prefix_mismatch_behavior", "drop_block"));
            body.put("thinking", thinking);
            extraBetas.add(BINDING_CONTROLS_BETA);
        }
        return new Prepared(apiKey, body, contextEditing, perMessageEffort, List.copyOf(extraBetas),
                request.model(), progressUpdates,
                shape.maxTokens() != null ? shape.maxTokens() : streamedMaxTokens(request), true);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> castThinking(Map<?, ?> map) {
        return (Map<String, Object>) map;
    }

    /**
     * Plafond de sortie d'un appel <b>en flux</b> (F-172 / SF-172-05). Le raisonnement compte dans
     * {@code max_tokens}, et les modèles récents raisonnent davantage à effort égal : à 16 384, un
     * tour escaladé était coupé avant d'avoir répondu. En flux, aucun délai HTTP ne borne la
     * longueur ; l'appel non streamé, lui, garde {@code agent-max-tokens}.
     *
     * <p>L'effort effectif est celui de la dernière consigne glissée dans la conversation
     * (F-134 / SF-134-05) s'il y en a une, sinon celui de la requête.</p>
     */
    private int streamedMaxTokens(AgentTurnRequest request) {
        String effort = request.reasoning() == null ? null : request.reasoning().effort();
        for (AgentMessage message : request.messages()) {
            if (message.isEffortDirective()) {
                effort = message.effort();
            }
        }
        int cap = effort != null && ESCALATED_EFFORTS.contains(effort)
                ? features.escalatedMaxTokens()
                : features.streamedMaxTokens();
        return Math.max(cap, properties.agentMaxTokens());
    }

    /**
     * Édition de contexte du tour (F-39 / SF-39-12) : demande au fournisseur d'écarter les résultats
     * d'outils périmés quand le contexte d'entrée dépasse le seuil.
     *
     * <p>C'est ici, et <b>nulle part ailleurs</b>, que le nom du mécanisme est écrit : le domaine
     * exprime une intention ({@link AgentContextPolicy}), pas une option d'API (décision D-L6-10).</p>
     *
     * <p>{@code clear_tool_inputs} n'est volontairement pas demandé (décision D-L6-8) : savoir qu'on
     * a lancé une commande il y a vingt itérations tient en quelques tokens et évite de la relancer ;
     * c'est sa <b>sortie</b> qui pèse.</p>
     *
     * @return vrai si l'appel doit porter l'en-tête beta correspondant
     */
    private boolean applyContextPolicy(Map<String, Object> body, AgentContextPolicy policy) {
        if (policy == null || !policy.pruneToolResults()) {
            return false;
        }
        body.put("context_management", Map.of("edits", List.of(Map.of(
                "type", CLEAR_TOOL_USES_EDIT,
                "trigger", Map.of("type", "input_tokens", "value", policy.triggerInputTokens()),
                "keep", Map.of("type", "tool_uses", "value", policy.keepRecentToolResults()),
                "clear_at_least",
                Map.of("type", "input_tokens", "value", policy.clearAtLeastInputTokens())))));
        return true;
    }

    /**
     * Appelle le fournisseur, en rejouant le <b>même</b> corps sur un refus temporaire
     * (F-39 / SF-39-11).
     *
     * <p>Le corps est calculé une fois par l'appelant (décision D-L6-6) : marqueurs
     * {@code cache_control} et blocs de raisonnement signés sont donc strictement identiques d'une
     * tentative à l'autre. Le reconstruire ferait glisser le marqueur de cache et transformerait un
     * réessai en écriture de cache payée deux fois.</p>
     *
     * <p>Un dépassement de délai n'est <b>pas</b> rejoué (décision D-L6-3) : l'appel a déjà consommé
     * une part du budget de tour, et le rejouer échangerait un échec lisible contre un tour qui
     * meurt au budget — ce que l'utilisateur lit comme une panne.</p>
     */
    private AgentTurn callWithRetry(String model, boolean contextEditing, ApiCall apiCall) {
        long waited = 0L;
        for (int attempt = 1; ; attempt++) {
            try {
                return apiCall.execute();
            } catch (RestClientResponseException ex) {
                int status = ex.getStatusCode().value();
                // Dépassement de la fenêtre du modèle (F-117 / SF-117-02) : un 400 « prompt too long »
                // n'est pas rejouable tel quel (le rejouer redonnerait le même 400) — il demande de
                // RÉDUIRE le contexte. On le traduit en signal neutre pour que la boucle compacte puis
                // relance, au lieu de mourir sans filet. Les autres 400 restent un échec fournisseur.
                if (status == 400 && isPromptTooLong(ex)) {
                    throw new AgentPromptTooLongException(
                            "Le contexte dépasse la fenêtre du modèle.", ex);
                }
                // Requête structurellement invalide (F-117 / SF-117-08) : séquence de messages
                // malformée (rôles non alternés, bloc vide…). Rejouer le même corps redonnerait le
                // même 400 — il faut RÉASSAINIR la séquence. Traduit en signal neutre distinct pour
                // que la boucle rebâtisse puis relance une fois, au lieu de mourir en provider_error.
                // Testé APRÈS « prompt too long » : ce cas aussi est un invalid_request_error, mais il
                // se compacte, il ne se réassainit pas.
                // F-310 / SF-310-01 : une image refusée n'est pas une séquence malformée — réassainir et
                // relancer la même image redonnerait le même refus. Testé AVANT.
                if (status == 400 && isImageRejected(ex)) {
                    log.warn("Image refusée par le fournisseur (modèle={}) : {}", model, providerErrorMessage(ex));
                    throw new AgentImageRejectedException("Une image de la requête est refusée.", ex);
                }
                if (status == 400 && isMalformedRequest(ex)) {
                    // Le message d'erreur seul, borné (F-117 / SF-117-11) : sans lui, diagnostiquer
                    // un fil bloqué exigeait de le reconstruire à la main depuis la base.
                    log.warn("Requête refusée comme malformée par le fournisseur (modèle={}) : {}",
                            model, providerErrorMessage(ex));
                    throw new AgentMalformedRequestException(
                            "La séquence de messages envoyée est invalide.", ex);
                }
                long delay = AgentRetryPolicy.retryableStatus(status) && retryPolicy.hasAttemptLeft(attempt)
                        ? retryPolicy.delayMs(attempt, retryAfterHeader(ex), waited)
                        : AgentRetryPolicy.NO_DELAY;
                if (delay == AgentRetryPolicy.NO_DELAY) {
                    throw providerFailure(model, ex);
                }
                // Ni la clé ni le corps de la réponse : seulement de quoi comprendre l'attente.
                log.warn("Fournisseur IA temporairement indisponible (statut={}, modèle={}), "
                        + "nouvelle tentative dans {} ms (tentative {}).", status, model, delay, attempt);
                sleep(delay);
                waited += delay;
            } catch (RestClientException ex) {
                throw providerFailure(model, ex);
            }
        }
    }

    /**
     * Une tentative d'appel. Le corps est calculé une fois par l'appelant ; un réessai rejoue cette
     * fonction, il ne la reconstruit pas (décision D-L6-6). Un {@link StreamingFallbackException} qui
     * en sort n'est <b>pas</b> un refus temporaire : il traverse la boucle de retry et déclenche le
     * repli non streamé (SF-116-01).
     */
    @FunctionalInterface
    private interface ApiCall {
        AgentTurn execute() throws RestClientException;
    }

    /**
     * Le fournisseur n'a pas su streamer (refus du flux, coupure, SSE illisible). Distinct d'un refus
     * temporaire {@code 429/529} : il n'est ni rejoué par la boucle de retry, ni transformé en échec
     * du tour — il fait <b>replier</b> sur l'appel complet (F-116 / SF-116-01).
     */
    private static final class StreamingFallbackException extends RuntimeException {
        StreamingFallbackException(String message) {
            super(message);
        }
    }

    /** En-tête commun aux deux modes d'appel — même URL, même version, même beta d'édition. */
    private RestClient.RequestBodySpec requestSpec(Prepared prepared) {
        RestClient.RequestBodySpec spec = restClient.post()
                .uri("/v1/messages")
                .header("x-api-key", prepared.apiKey())
                .header("anthropic-version", properties.version())
                .contentType(MediaType.APPLICATION_JSON);
        List<String> betas = new ArrayList<>(4);
        if (prepared.contextEditing()) {
            betas.add(CONTEXT_MANAGEMENT_BETA);
        }
        if (prepared.perMessageEffort()) {
            betas.add(PER_MESSAGE_EFFORT_BETA);
        }
        betas.addAll(prepared.extraBetas());
        if (!betas.isEmpty()) {
            spec = spec.header("anthropic-beta", String.join(",", betas));
        }
        return spec;
    }

    /** Appel complet (non streamé) : la réponse entière du fournisseur en une fois. */
    private JsonNode sendNonStreamed(Prepared prepared) {
        return requestSpec(prepared)
                .body(prepared.body())
                .retrieve()
                .body(JsonNode.class);
    }

    /**
     * Appel <b>streamé</b> : consomme le flux SSE et reconstitue l'objet réponse à l'identique.
     *
     * <p>Un refus temporaire {@code 429/529} remonte en {@link RestClientResponseException} pour être
     * rejoué par {@link #callWithRetry} exactement comme le non streamé. Tout autre échec du flux
     * (statut d'erreur, coupure, SSE illisible) remonte en {@link StreamingFallbackException} pour
     * déclencher le repli.</p>
     */
    private AgentTurn streamTurn(Prepared prepared, Map<String, Object> streamBody,
            AgentTextListener textListener) {
        // Surveillance d'emballement (F-172 / SF-172-07) : seulement si le raisonnement est actif et
        // que le plafond laisse la place de dépasser le seuil. Sinon, lecture strictement antérieure.
        if (prepared.reasoningActive() && features.runawayWatchFor(prepared.streamedMaxTokens())) {
            return watchedStreamTurn(prepared, streamBody, textListener);
        }
        return requestSpec(prepared)
                .accept(MediaType.TEXT_EVENT_STREAM)
                .body(streamBody)
                .exchange((request, response) -> {
                    HttpStatusCode status = response.getStatusCode();
                    if (status.isError()) {
                        // 429/529 : rejoués par la boucle de retry, avec l'en-tête Retry-After.
                        if (AgentRetryPolicy.retryableStatus(status.value())) {
                            throw new RestClientResponseException("Refus temporaire du flux",
                                    status, status.toString(), response.getHeaders(),
                                    readErrorBody(response.getBody()), StandardCharsets.UTF_8);
                        }
                        // Refus permanent du flux : on replie plutôt que de tuer le tour.
                        throw new StreamingFallbackException("statut " + status.value());
                    }
                    return toTurn(parseSse(response.getBody(), textListener, prepared.progressUpdates()),
                            prepared);
                });
    }

    /**
     * Appel streamé <b>surveillé</b> (F-172 / SF-172-07) : même requête, même reconstitution, mais le
     * flux est lu par un fil dédié et le fil de l'appel interroge le détecteur d'emballement à chaque
     * événement et à chaque seconde de silence — un raisonnement caché n'émet rien.
     *
     * <p>La réponse HTTP n'est pas fermée par le client ({@code close=false}) : elle l'est par le fil
     * lecteur, le seul qui puisse le faire sans attendre (la lecture tient un verrou, et la fermeture
     * standard viderait d'abord le flux jusqu'à son terme). Sur coupure, il ferme la connexion dès
     * qu'il reprend la main, ce qui arrête la génération chez le fournisseur.</p>
     */
    private AgentTurn watchedStreamTurn(Prepared prepared, Map<String, Object> streamBody,
            AgentTextListener textListener) {
        return requestSpec(prepared)
                .accept(MediaType.TEXT_EVENT_STREAM)
                .body(streamBody)
                .exchange((request, response) -> {
                    HttpStatusCode status = response.getStatusCode();
                    if (status.isError()) {
                        try {
                            // 429/529 : rejoués par la boucle de retry, avec l'en-tête Retry-After.
                            if (AgentRetryPolicy.retryableStatus(status.value())) {
                                throw new RestClientResponseException("Refus temporaire du flux",
                                        status, status.toString(), response.getHeaders(),
                                        readErrorBody(response.getBody()), StandardCharsets.UTF_8);
                            }
                            throw new StreamingFallbackException("statut " + status.value());
                        } finally {
                            response.close();
                        }
                    }
                    InputStream body;
                    try {
                        body = response.getBody();
                    } catch (IOException ex) {
                        response.close();
                        throw new StreamingFallbackException("flux illisible");
                    }
                    if (body == null) {
                        response.close();
                        throw new StreamingFallbackException("flux vide");
                    }
                    return toTurn(readWatched(body, response, textListener, prepared), prepared);
                }, false);
    }

    /** Fin du flux, posée par le fil lecteur (SF-172-07). */
    private static final Object END_OF_STREAM = new Object();

    /** Coupure du flux, posée par le fil lecteur (SF-172-07). */
    private record ReaderFailure(IOException cause) {
    }

    /**
     * Lit le flux SSE par un fil dédié et le reconstitue sur le fil de l'appel, sous la surveillance
     * du détecteur d'emballement (F-172 / SF-172-07). Mêmes événements, même ordre, même état que
     * {@link #parseSse} : seule la source des lignes change, et le texte part à l'écran depuis le même
     * fil qu'avant.
     */
    private JsonNode readWatched(InputStream body, org.springframework.http.client.ClientHttpResponse response,
            AgentTextListener textListener, Prepared prepared) {
        java.util.concurrent.BlockingQueue<Object> lines = new java.util.concurrent.LinkedBlockingQueue<>();
        java.util.concurrent.atomic.AtomicBoolean cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.atomic.AtomicLong cutAt = new java.util.concurrent.atomic.AtomicLong(-1L);
        Thread.ofVirtual().name("agent-sse-reader").start(() -> {
            try (BufferedReader reader =
                    new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8))) {
                String line;
                while (!cancelled.get() && (line = reader.readLine()) != null) {
                    lines.add(line);
                }
                lines.add(END_OF_STREAM);
            } catch (IOException ex) {
                lines.add(new ReaderFailure(ex));
            } finally {
                response.close();
                long cut = cutAt.get();
                if (cut >= 0) {
                    // Rien n'est caché : jusqu'ici, la génération a pu continuer chez le fournisseur.
                    log.info("Flux coupé pour emballement fermé {} ms après la coupure.",
                            Math.max(0L, clock.getAsLong() - cut));
                }
            }
        });
        RunawayDetector detector = new RunawayDetector(features.runawayTokens(),
                features.runawayTokensPerSecond(), clock.getAsLong());
        ParseState state = new ParseState(textListener, prepared.progressUpdates());
        state.detector = detector;
        state.clock = clock;
        boolean interrupted = false;
        try {
            StringBuilder data = new StringBuilder();
            while (true) {
                Object item;
                try {
                    item = lines.poll(watchTickMillis, java.util.concurrent.TimeUnit.MILLISECONDS);
                } catch (InterruptedException ex) {
                    // Comme la lecture bloquante d'avant : une interruption ne coupe pas le flux.
                    interrupted = true;
                    continue;
                }
                if (item == null) {
                    checkRunaway(detector, state, prepared);
                    continue;
                }
                if (item == END_OF_STREAM) {
                    break;
                }
                if (item instanceof ReaderFailure) {
                    throw new StreamingFallbackException("flux coupé");
                }
                String line = (String) item;
                if (line.isEmpty()) {
                    // Ligne vide = fin d'un événement : on traite la donnée accumulée.
                    if (handleEvent(data, state)) {
                        break;
                    }
                    checkRunaway(detector, state, prepared);
                } else if (line.startsWith("data:")) {
                    data.append(line.substring(5).stripLeading());
                }
            }
            if (!state.completed) {
                handleEvent(data, state);
            }
        } catch (RunawayCut cut) {
            cutAt.set(clock.getAsLong());
            cancelled.set(true);
            throw cut;
        } catch (RuntimeException ex) {
            cancelled.set(true);
            throw ex;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        if (!state.completed) {
            throw new StreamingFallbackException("flux clos avant la fin");
        }
        return state.toMessage();
    }

    /** Coupe l'appel si le détecteur conclut à l'emballement (F-172 / SF-172-07). */
    private void checkRunaway(RunawayDetector detector, ParseState state, Prepared prepared) {
        long now = clock.getAsLong();
        if (!detector.runaway(now)) {
            return;
        }
        int input = state.usage.path("input_tokens").asInt(0);
        int cacheRead = state.usage.path("cache_read_input_tokens").asInt(0);
        int cacheWrite = state.usage.path("cache_creation_input_tokens").asInt(0);
        AgentTurn.ModelUsage usage = new AgentTurn.ModelUsage(prepared.model(), input,
                detector.producedTokens(now), cacheRead, cacheWrite, shortCacheWrite(state.usage));
        throw new RunawayCut(usage, input + cacheRead + cacheWrite, detector.diagnostic(now));
    }

    /**
     * Coupure d'un appel emballé (F-172 / SF-172-07). Ni un refus temporaire (non rejouée par la boucle
     * de retry), ni un échec du flux (pas de repli non streamé) : elle remonte jusqu'à la relance.
     */
    private static final class RunawayCut extends RuntimeException {
        private final transient AgentTurn.ModelUsage usage;
        private final int contextTokens;
        private final String diagnostic;

        /**
         * @param usage         usage de l'appel coupé : entrée exacte ({@code message_start}), sortie
         *                      rapportée ou estimée
         * @param contextTokens contexte d'entrée (entrée + cache lu + cache écrit)
         * @param diagnostic    résumé chiffré du flux, sans contenu
         */
        RunawayCut(AgentTurn.ModelUsage usage, int contextTokens, String diagnostic) {
            super("emballement", null, false, false);
            this.usage = usage;
            this.contextTokens = contextTokens;
            this.diagnostic = diagnostic;
        }

        AgentTurn.ModelUsage usage() {
            return usage;
        }

        int contextTokens() {
            return contextTokens;
        }

        String diagnostic() {
            return diagnostic;
        }
    }

    /** Lit au mieux le corps d'erreur pour l'en-tête de retry ; jamais bloquant. */
    private static byte[] readErrorBody(InputStream body) {
        try (InputStream in = body) {
            return in == null ? new byte[0] : in.readAllBytes();
        } catch (IOException ex) {
            return new byte[0];
        }
    }

    /**
     * Reconstitue l'objet réponse d'Anthropic à partir de son flux SSE (F-116 / SF-116-01) et pousse
     * les deltas de <b>texte</b> dans {@code textListener} au fil de l'eau.
     *
     * <p>Les blocs sont assemblés dans l'ordre d'index : {@code text} concatène ses
     * {@code text_delta} ; {@code tool_use} concatène ses {@code input_json_delta} puis parse le JSON
     * accumulé ; {@code thinking} concatène ses {@code thinking_delta} et pose sa {@code signature}.
     * L'{@code usage} vient de {@code message_start} (entrée + cache) et de {@code message_delta}
     * (sortie finale) ; le {@code stop_reason} de {@code message_delta}. Le résultat a exactement la
     * forme qu'attend {@code toTurn} : l'équivalence avec le non streamé est mécanique.</p>
     *
     * <p>Le raisonnement <b>n'est jamais</b> poussé dans le sink : il n'est pas la réponse
     * (SF-39-10).</p>
     */
    private JsonNode parseSse(InputStream body, AgentTextListener textListener, boolean progressUpdates) {
        if (body == null) {
            throw new StreamingFallbackException("flux vide");
        }
        ParseState state = new ParseState(textListener, progressUpdates);
        try (BufferedReader reader =
                new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8))) {
            StringBuilder data = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isEmpty()) {
                    // Ligne vide = fin d'un événement : on traite la donnée accumulée.
                    if (handleEvent(data, state)) {
                        break;
                    }
                } else if (line.startsWith("data:")) {
                    // Une donnée peut être répartie sur plusieurs lignes `data:` (concaténées).
                    data.append(line.substring(5).stripLeading());
                }
                // Les lignes `event:`/`id:`/`:comment` sont ignorées : le type vit dans la donnée.
            }
            // Flux clos sans ligne vide finale : la dernière donnée reste à traiter (robustesse).
            if (!state.completed) {
                handleEvent(data, state);
            }
        } catch (IOException ex) {
            throw new StreamingFallbackException("flux coupé");
        }
        if (!state.completed) {
            // Flux clos avant `message_stop` : réponse incomplète, on replie.
            throw new StreamingFallbackException("flux clos avant la fin");
        }
        return state.toMessage();
    }

    /**
     * Traite la donnée accumulée d'un événement SSE ; vide {@code data}. Retourne {@code true} sur
     * {@code message_stop} (fin du flux).
     */
    private boolean handleEvent(StringBuilder data, ParseState state) {
        if (data.length() == 0) {
            return false;
        }
        JsonNode event = readEvent(data.toString());
        data.setLength(0);
        if (event == null) {
            return false;
        }
        String type = event.path("type").asText("");
        if ("error".equals(type)) {
            throw new StreamingFallbackException("événement error");
        }
        if ("message_stop".equals(type)) {
            state.completed = true;
            return true;
        }
        state.apply(event, type);
        return false;
    }

    /**
     * État de reconstruction d'un flux SSE (F-116 / SF-116-01) : blocs assemblés par index, JSON
     * d'entrée d'outils accumulé, {@code usage}, {@code stop_reason} et éditions de contexte. Assemble
     * un objet réponse ayant exactement la forme qu'attend {@code toTurn}.
     */
    private static final class ParseState {

        private final List<ObjectNode> blocks = new ArrayList<>();
        private final List<StringBuilder> toolInputJson = new ArrayList<>();
        private final ObjectNode usage = MAPPER.createObjectNode();
        private final AgentTextListener textListener;
        private ObjectNode contextManagement;
        private String stopReason;
        /** Détail d'un refus (F-172 / SF-172-01) : porté par {@code message_delta}, à côté du motif. */
        private ObjectNode stopDetails;
        /** Modèle qui a produit le message, annoncé par {@code message_start}. */
        private String model;
        /** Blocs de raisonnement écartés par le fournisseur (D5), annoncés par le message. */
        private JsonNode inputTransformations;
        /** Identifiant de la réponse et diagnostic de cache (F-276 / SF-276-01), portés par {@code message_start}. */
        private String messageId;
        private JsonNode diagnostics;
        private boolean completed;
        /** Détecteur d'emballement (F-172 / SF-172-07), {@code null} hors surveillance. */
        private RunawayDetector detector;
        private java.util.function.LongSupplier clock;

        /** Vrai si les blocs {@code thinking} non vides sont des notes de progression (SF-172-04). */
        private final boolean progressUpdates;
        /** Dernier bloc dont un morceau est parti à l'écran, et s'il était une note de progression. */
        private int lastEmittedIndex = -1;
        private boolean lastEmittedWasProgress;

        ParseState(AgentTextListener textListener, boolean progressUpdates) {
            this.textListener = textListener;
            this.progressUpdates = progressUpdates;
        }

        /**
         * Pousse un morceau à l'écran. Une note de progression est séparée de ce qui l'entoure par
         * une ligne vide (F-172 / SF-172-04) ; entre deux blocs de texte, rien ne change.
         */
        private void emit(int index, String piece, boolean progress) {
            if (lastEmittedIndex >= 0 && index != lastEmittedIndex && (progress || lastEmittedWasProgress)) {
                textListener.onTextDelta("\n\n");
            }
            textListener.onTextDelta(piece);
            lastEmittedIndex = index;
            lastEmittedWasProgress = progress;
        }

        /** Rapporte l'événement au détecteur d'emballement, s'il y en a un (F-172 / SF-172-07). */
        private void observe(JsonNode event, String type) {
            if (detector == null) {
                return;
            }
            switch (type) {
                case "message_start" -> detector.messageStarted(clock.getAsLong());
                case "content_block_start" -> detector.blockStarted(
                        event.path("content_block").path("type").asText(""),
                        event.path("content_block").path("name").asText(""));
                case "content_block_stop" -> detector.blockStopped();
                case "content_block_delta" -> {
                    JsonNode delta = event.path("delta");
                    switch (delta.path("type").asText("")) {
                        case "text_delta" -> detector.text(delta.path("text").asText(""));
                        case "thinking_delta" -> detector.reasoning(delta.path("thinking").asText(""));
                        case "input_json_delta" -> detector.toolInput(delta.path("partial_json").asText(""));
                        default -> detector.otherEvent();
                    }
                }
                case "message_delta" -> {
                    detector.otherEvent();
                    JsonNode output = event.path("usage").path("output_tokens");
                    if (output.isNumber()) {
                        detector.reportedOutput(output.asInt(0));
                    }
                }
                default -> detector.otherEvent();
            }
        }

        void apply(JsonNode event, String type) {
            observe(event, type);
            switch (type) {
                case "message_start" -> {
                    copyUsage(event.path("message").path("usage"), usage, true);
                    String announced = event.path("message").path("model").asText("");
                    if (!announced.isEmpty()) {
                        model = announced;
                    }
                    JsonNode transformations = event.path("message").path("input_transformations");
                    if (transformations.isArray()) {
                        inputTransformations = transformations.deepCopy();
                    }
                    String id = event.path("message").path("id").asText("");
                    if (!id.isEmpty()) {
                        messageId = id;
                    }
                    if (event.path("message").has("diagnostics")) {
                        diagnostics = event.path("message").get("diagnostics").deepCopy();
                    }
                    JsonNode ctx = event.path("message").path("context_management");
                    if (ctx.isObject()) {
                        contextManagement = ctx.deepCopy();
                    }
                }
                case "content_block_start" -> {
                    JsonNode block = event.path("content_block");
                    blocks.add(block.isObject() ? block.deepCopy() : MAPPER.createObjectNode());
                    toolInputJson.add(new StringBuilder());
                }
                case "content_block_delta" -> applyDelta(event);
                case "message_delta" -> {
                    String sr = event.path("delta").path("stop_reason").asText(null);
                    if (sr != null && !sr.isEmpty()) {
                        stopReason = sr;
                    }
                    JsonNode details = event.path("delta").path("stop_details");
                    if (details.isObject()) {
                        stopDetails = details.deepCopy();
                    }
                    // Après un repli en cours de flux, le compte est redonné ici (SF-172-05).
                    JsonNode transformations = event.path("input_transformations");
                    if (!transformations.isArray()) {
                        transformations = event.path("delta").path("input_transformations");
                    }
                    if (transformations.isArray()) {
                        inputTransformations = transformations.deepCopy();
                    }
                    // La sortie finale (cumulée) vit ici ; l'entrée et le cache restent ceux du start.
                    copyUsage(event.path("usage"), usage, false);
                    JsonNode ctx = event.path("context_management");
                    if (ctx.isObject()) {
                        contextManagement = ctx.deepCopy();
                    }
                }
                default -> {
                    // `content_block_stop`, `ping`, types inconnus : rien à reconstituer.
                }
            }
        }

        /** Applique un {@code content_block_delta} au bloc concerné, en poussant le texte au fil de l'eau. */
        private void applyDelta(JsonNode event) {
            int index = event.path("index").asInt(-1);
            if (index < 0 || index >= blocks.size()) {
                return;
            }
            ObjectNode block = blocks.get(index);
            JsonNode delta = event.path("delta");
            switch (delta.path("type").asText("")) {
                case "text_delta" -> {
                    String piece = delta.path("text").asText("");
                    block.put("text", block.path("text").asText("") + piece);
                    // Le SEUL point où le texte part vers l'écran au fil de l'eau (F-116).
                    if (!piece.isEmpty()) {
                        emit(index, piece, false);
                    }
                }
                case "input_json_delta" ->
                        toolInputJson.get(index).append(delta.path("partial_json").asText(""));
                case "thinking_delta" -> {
                    // Le raisonnement se reconstitue, mais ne rejoint JAMAIS le texte de la réponse.
                    String piece = delta.path("thinking").asText("");
                    block.put("thinking", block.path("thinking").asText("") + piece);
                    // Sauf la note de progression d'un modèle qui en écrit (F-172 / SF-172-04) : avec
                    // `display: "updates"`, un bloc de raisonnement non vide EST la narration entre
                    // deux outils — la taire rendrait le terminal muet le temps du tour.
                    if (progressUpdates && !piece.isEmpty()) {
                        emit(index, piece, true);
                    }
                }
                case "signature_delta" ->
                        block.put("signature",
                                block.path("signature").asText("") + delta.path("signature").asText(""));
                default -> {
                    // Type de delta inconnu : ignoré, la reconstitution reste valide.
                }
            }
        }

        /** Assemble l'objet réponse équivalent à un appel non streamé. */
        JsonNode toMessage() {
            // Chaque bloc `tool_use` reçoit son `input` reconstitué depuis le JSON accumulé.
            for (int i = 0; i < blocks.size(); i++) {
                ObjectNode block = blocks.get(i);
                String blockType = block.path("type").asText("");
                // F-188 / SF-188-01 : l'appel d'outil serveur reçoit aussi son `input` en deltas.
                if ("tool_use".equals(blockType)
                        || ("server_tool_use".equals(blockType) && toolInputJson.get(i).length() > 0)) {
                    block.set("input", parseToolInput(toolInputJson.get(i)));
                }
            }
            ObjectNode message = MAPPER.createObjectNode();
            if (messageId != null) {
                message.put("id", messageId);
            }
            if (diagnostics != null) {
                message.set("diagnostics", diagnostics);
            }
            ArrayNode content = message.putArray("content");
            blocks.forEach(content::add);
            message.put("stop_reason", stopReason == null ? "" : stopReason);
            if (stopDetails != null) {
                message.set("stop_details", stopDetails);
            }
            if (model != null) {
                message.put("model", model);
            }
            if (inputTransformations != null) {
                message.set("input_transformations", inputTransformations);
            }
            message.set("usage", usage);
            if (contextManagement != null) {
                message.set("context_management", contextManagement);
            }
            return message;
        }
    }

    /**
     * Reporte l'{@code usage} du flux dans l'accumulateur. Depuis {@code message_start} on prend
     * l'entrée et le cache ; depuis {@code message_delta} la sortie finale. Ne jamais écraser une
     * valeur d'entrée déjà posée par une valeur absente : le compteur de quota doit rester identique
     * au non streamé (SF-39-01).
     */
    private static void copyUsage(JsonNode source, ObjectNode target, boolean input) {
        if (source == null || !source.isObject()) {
            return;
        }
        if (input) {
            copyIntField(source, target, "input_tokens");
            copyIntField(source, target, "cache_creation_input_tokens");
            copyIntField(source, target, "cache_read_input_tokens");
            // F-315 / SF-315-01 : la ventilation par durée, sans laquelle le coût serait compté au tarif long.
            JsonNode creation = source.path("cache_creation");
            if (creation.isObject()) {
                target.set("cache_creation", creation.deepCopy());
            }
        }
        // La sortie est portée par les deux événements ; celle de `message_delta` (cumulée) prime.
        copyIntField(source, target, "output_tokens");
        // Les recherches web arrivent dans `message_delta` (F-133 / SF-133-08). Le compteur est
        // recopié tel quel : le streamé doit rendre le même coût que le non streamé, sans quoi la
        // dépense dépendrait du mode d'appel.
        JsonNode serverTools = source.path("server_tool_use");
        if (serverTools.isObject()) {
            ObjectNode copy = target.has("server_tool_use") && target.get("server_tool_use").isObject()
                    ? (ObjectNode) target.get("server_tool_use")
                    : target.putObject("server_tool_use");
            copyIntField(serverTools, copy, "web_search_requests");
        }
        // Ventilation par tentative (F-172 / SF-172-03) : recopiée telle quelle, la dernière vue
        // l'emporte — c'est elle qui fait foi pour le coût.
        JsonNode iterations = source.path("iterations");
        if (iterations.isArray() && !iterations.isEmpty()) {
            target.set("iterations", iterations.deepCopy());
        }
    }

    private static void copyIntField(JsonNode source, ObjectNode target, String field) {
        if (source.hasNonNull(field)) {
            target.put(field, source.path(field).asInt(0));
        }
    }

    /** Lit un événement SSE (une donnée JSON) ; une donnée illisible est ignorée, pas fatale. */
    private static JsonNode readEvent(String data) {
        try {
            return MAPPER.readTree(data);
        } catch (IOException ex) {
            return null;
        }
    }

    /** Parse le JSON d'entrée d'un {@code tool_use} accumulé ; vide ou illisible ⇒ objet vide. */
    private static JsonNode parseToolInput(StringBuilder json) {
        if (json == null || json.length() == 0) {
            return MAPPER.createObjectNode();
        }
        try {
            JsonNode parsed = MAPPER.readTree(json.toString());
            return parsed == null || parsed.isMissingNode() ? MAPPER.createObjectNode() : parsed;
        } catch (IOException ex) {
            // Un `input` illisible rend le tour inexploitable : on replie sur l'appel complet.
            throw new StreamingFallbackException("input d'outil illisible");
        }
    }

    /** Message neutre : ni la clé ni la réponse brute du fournisseur ne remontent au client. */
    private AIProviderException providerFailure(String model, RestClientException ex) {
        // F-262 / SF-262-01 : le motif du refus (statut, type, message du fournisseur) — sans lui, une requête que le
        // modèle refuse toujours passait pour une panne. Ni la clé ni le contenu de la requête ne sont journalisés.
        log.warn("Appel agent au fournisseur IA en échec (modèle={}){}", model, refusalMotive(ex));
        return new AIProviderException("Échec de l'appel au fournisseur IA.", ex);
    }

    /**
     * F-262 / SF-262-01 — « statut=400 type=invalid_request_error message=… » pour une réponse d'erreur du fournisseur,
     * la classe de l'erreur sinon. Le message est celui de l'API (il décrit la requête refusée, jamais la clé), borné
     * à 300 caractères, sur une ligne.
     */
    static String refusalMotive(RestClientException ex) {
        if (!(ex instanceof RestClientResponseException response)) {
            return ex == null ? "" : " cause=" + ex.getClass().getSimpleName();
        }
        String type;
        try {
            type = MAPPER.readTree(response.getResponseBodyAsString()).path("error").path("type").asText("");
        } catch (com.fasterxml.jackson.core.JsonProcessingException | IllegalArgumentException e) {
            type = "";
        }
        String message = providerErrorMessage(response).replaceAll("[\\r\\n]+", " ").strip();
        return " statut=" + response.getStatusCode().value() + (type.isEmpty() ? "" : " type=" + type)
                + (message.isEmpty() ? "" : " message=" + message);
    }

    /**
     * Vrai si ce refus est le 400 « prompt too long » du fournisseur (F-117 / SF-117-02). On se fie
     * au <b>corps</b> du message d'erreur ({@code "prompt is too long: N tokens > M maximum"}) plutôt
     * qu'à un code dédié, qui n'existe pas : le fournisseur range ce cas dans un
     * {@code invalid_request_error} générique. La comparaison est insensible à la casse et tolère
     * l'absence de corps.
     */
    private static boolean isPromptTooLong(RestClientResponseException ex) {
        String body = ex.getResponseBodyAsString();
        if (body == null || body.isBlank()) {
            return false;
        }
        return body.toLowerCase(java.util.Locale.ROOT).contains("prompt is too long");
    }

    /**
     * Vrai si ce 400 signale une <b>requête structurellement invalide</b> — séquence de messages
     * malformée (F-117 / SF-117-08). Le fournisseur range ces refus dans un {@code invalid_request_error}
     * dont le message cite la structure fautive : rôles non alternés (« roles must alternate »),
     * message de tête d'un mauvais rôle, bloc de contenu vide (« text content blocks must be
     * non-empty »)… On reconnaît donc un corps {@code invalid_request} portant sur {@code messages},
     * {@code role} ou {@code content}, insensible à la casse. À tester <b>après</b>
     * {@link #isPromptTooLong(RestClientResponseException)} : ce dernier est aussi un
     * {@code invalid_request_error}, mais il se compacte, il ne se réassainit pas. Un autre 400
     * (modèle inconnu, authentification…) n'est pas structurel et reste un échec fournisseur.
     */
    private static boolean isMalformedRequest(RestClientResponseException ex) {
        String body = ex.getResponseBodyAsString();
        if (body == null || body.isBlank()) {
            return false;
        }
        String lower = body.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("invalid_request")
                && (lower.contains("role") || lower.contains("messages") || lower.contains("content"));
    }

    /**
     * Vrai si ce 400 porte sur une <b>image</b> (F-310 / SF-310-01) : dimensions, poids ou contenu. Jugé sur le
     * message du fournisseur, qui nomme alors l'image ({@code …image.source…}, « image dimensions »…).
     */
    private static boolean isImageRejected(RestClientResponseException ex) {
        String message = providerErrorMessage(ex).toLowerCase(java.util.Locale.ROOT);
        return message.contains("image.source") || message.contains("image dimensions")
                || message.contains("image exceeds") || message.contains("process image");
    }

    /** Champ {@code error.message} du corps d'erreur, borné à 300 caractères ; vide s'il manque. */
    private static String providerErrorMessage(RestClientResponseException ex) {
        try {
            String message = MAPPER.readTree(ex.getResponseBodyAsString()).path("error").path("message")
                    .asText("");
            return message.length() <= 600 ? message : message.substring(0, 600) + "…";
        } catch (com.fasterxml.jackson.core.JsonProcessingException | IllegalArgumentException e) {
            return "";
        }
    }

    /** Première valeur de l'en-tête {@code Retry-After}, ou {@code null}. */
    private static String retryAfterHeader(RestClientResponseException ex) {
        HttpHeaders headers = ex.getResponseHeaders();
        return headers == null ? null : headers.getFirst(HttpHeaders.RETRY_AFTER);
    }

    /**
     * Attente d'un réessai. Une interruption n'est pas avalée : le flag est reposé pour que le
     * thread de la boucle reste interruptible, et l'échec remonte tout de suite.
     */
    private void sleep(long millis) {
        try {
            sleeper.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AIProviderException("Appel au fournisseur IA interrompu.", ex);
        }
    }

    /**
     * Réglage de raisonnement du tour (F-39 / SF-39-10).
     *
     * <p><b>Adaptatif écrit explicitement</b> (décision D-L5-2) : sur le modèle cible, omettre
     * {@code thinking} revient au même — mais sur le modèle précédent, l'omission veut dire
     * <b>aucun raisonnement</b>. Un paramètre dont le sens dépend du modèle n'en est pas un.</p>
     *
     * <p>L'effort vit dans {@code output_config}, pas à la racine de la requête.</p>
     */
    private void applyReasoning(Map<String, Object> body, AgentReasoning reasoning) {
        if (reasoning == null) {
            return;
        }
        if (reasoning.adaptive()) {
            body.put("thinking", Map.of("type", "adaptive"));
        }
        if (StringUtils.hasText(reasoning.effort())) {
            body.put("output_config", Map.of("effort", reasoning.effort()));
        }
    }

    /**
     * Traduit la panoplie, en posant un marqueur de cache sur le <b>dernier</b> outil
     * (F-134 / SF-134-02).
     *
     * <p><b>Pourquoi il manquait, et pourquoi il compte.</b> La panoplie ouvre le ruban : elle est
     * rendue <b>avant</b> la consigne système et l'historique. Elle était pourtant le seul segment
     * sans marqueur — le fournisseur ne pouvait donc jamais reprendre la lecture à cet endroit,
     * le plus en amont de tous.</p>
     */
    /**
     * La consigne système en blocs de texte (F-301 / SF-301-01). Sans coupe : un bloc, avec son repère de cache — la
     * forme d'avant. Avec une coupe : la partie commune aux terminaux d'un poste puis la partie propre au terminal,
     * chacune sous son repère ; leur concaténation est {@code system} au caractère près. Un autre terminal du même
     * poste relit ainsi la partie commune au lieu de la réécrire.
     */
    static List<Map<String, Object>> systemBlocks(String system, int split) {
        if (split <= 0 || split >= system.length()) {
            return List.of(cached(Map.of("type", "text", "text", system)));
        }
        return List.of(cached(Map.of("type", "text", "text", system.substring(0, split))),
                cached(Map.of("type", "text", "text", system.substring(split))));
    }

    private List<Map<String, Object>> toApiTools(List<AgentTool> tools, AgentCallShape shape, boolean markLast) {
        List<Map<String, Object>> apiTools = new ArrayList<>(tools.size() + 2);
        for (AgentTool tool : tools) {
            if (shape.strictTools()) {
                // F-235 / SF-235-01 (D7) : arguments toujours conformes au schéma.
                apiTools.add(Map.of(
                        "name", tool.name(),
                        "description", tool.description(),
                        "input_schema", tool.inputSchema(),
                        "strict", true));
            } else {
                apiTools.add(Map.of(
                        "name", tool.name(),
                        "description", tool.description(),
                        "input_schema", tool.inputSchema()));
            }
        }
        if (shape.serverTools()) {
            apiTools.addAll(SERVER_TOOLS);
        }
        if (markLast && !apiTools.isEmpty()) {
            apiTools.set(apiTools.size() - 1, cached(apiTools.get(apiTools.size() - 1)));
        }
        return apiTools;
    }

    /**
     * Traduit l'historique, en posant un marqueur de cache sur le <b>dernier bloc du dernier
     * message</b> (F-39 / SF-39-01).
     *
     * <p>Le marqueur glisse d'une itération à l'autre : celle qui l'écrit paie l'écriture une fois,
     * toutes les suivantes relisent le segment à une fraction du prix (D2). Sur un tour de 30
     * itérations, chaque segment est écrit une fois et relu jusqu'à 29 fois.</p>
     */
    private List<Map<String, Object>> toApiMessages(List<AgentMessage> rawMessages, boolean cacheLast,
            Map<String, Object> marker) {
        // Point de passage UNIQUE vers le fournisseur (F-117 / SF-117-08) : la séquence est assainie
        // ICI, avant tout envoi (streamé, non streamé, synthèse, exploration, compaction), pour être
        // toujours structurellement valide — alternance stricte, démarrage sur `user`, pas de bloc
        // vide. Déterministe et sans perte de contenu : le préfixe stable reste stable (cache de
        // prompt préservé), et un fil déjà en mauvais état (USER orphelins) remarche au rejeu.
        List<AgentMessage> messages = AgentMessageSanitizer.sanitize(rawMessages);
        List<Map<String, Object>> apiMessages = new ArrayList<>(messages.size());
        // Un marqueur INTERMÉDIAIRE, en plus du dernier (F-134 / SF-134-02). Pour retrouver le
        // ruban précédent, le fournisseur part du marqueur et remonte AU PLUS VINGT positions :
        // au-delà, il ne trouve rien et réécrit tout, sans rien signaler. Or un tour d'agent à
        // quinze étapes ajoute une trentaine de positions. Un repère à mi-chemin garantit qu'il en
        // reste toujours un à portée.
        int intermediate = messages.size() > INTERMEDIATE_MARKER_GAP + 1
                ? messages.size() - 1 - INTERMEDIATE_MARKER_GAP
                : -1;
        for (int i = 0; i < messages.size(); i++) {
            AgentMessage message = messages.get(i);
            if (message.isEffortDirective()) {
                // Contenu VIDE : c'est ce qui dispense ce message des règles de placement des
                // autres messages système, et ce qui fait qu'il ne coûte presque rien.
                apiMessages.add(Map.of("role", "system", "content", List.of(),
                        "output_config", Map.of("effort", message.effort())));
                continue;
            }
            // Un message sans contenu — une consigne d'effort — ne peut pas porter de marqueur :
            // il n'a aucun bloc où le poser, et le fournisseur le refuserait.
            // F-188 / SF-188-01 : jamais de marqueur sur un bloc d'outil serveur (rejoué à l'identique) ;
            // un message qui finit par l'un d'eux — la reprise d'une pause — n'en porte pas.
            // F-239 / SF-239-11 — `cacheLast` faux : le marqueur final recule d'un message (le dernier, volatil,
            // n'est pas écrit en cache ; tout ce qui le précède est relu).
            int last = cacheLast || messages.size() < 2 ? messages.size() - 1 : messages.size() - 2;
            boolean marked = (i == last || i == intermediate)
                    && !message.content().isEmpty()
                    && !(message.content().get(message.content().size() - 1) instanceof AgentContentBlock.ServerTool);
            List<Map<String, Object>> blocks = new ArrayList<>(message.content().size());
            for (int j = 0; j < message.content().size(); j++) {
                Map<String, Object> block = toApiBlock(message.content().get(j));
                if (marked && j == message.content().size() - 1) {
                    block = cached(block, marker);
                }
                blocks.add(block);
            }
            apiMessages.add(Map.of("role", message.role(), "content", blocks));
        }
        return apiMessages;
    }

    /**
     * Bloc d'outil serveur (F-188 / SF-188-01) : {@code server_tool_use} et tout résultat
     * {@code *_tool_result} rendu par le fournisseur (recherche web, lecture web, exécution de code…).
     * Le {@code tool_result} de NOS outils n'apparaît jamais dans une réponse : il est exclu.
     */
    static boolean isServerToolBlock(String type) {
        return "server_tool_use".equals(type)
                || (type.endsWith("_tool_result") && !"tool_result".equals(type));
    }

        /** Copie d'un bloc portant le marqueur de cache. Le bloc d'origine reste immuable. */
    private static Map<String, Object> cached(Map<String, Object> block) {
        return cached(block, CACHE_CONTROL);
    }

    private static Map<String, Object> cached(Map<String, Object> block, Map<String, Object> marker) {
        Map<String, Object> marked = new HashMap<>(block);
        marked.put("cache_control", marker);
        return marked;
    }

    private Map<String, Object> toApiBlock(AgentContentBlock block) {
        return switch (block) {
            case AgentContentBlock.Text text -> Map.of("type", "text", "text", text.text());
            case AgentContentBlock.ToolUse use -> Map.of(
                    "type", "tool_use", "id", use.id(), "name", use.name(), "input", use.input());
            // Réémis tels quels (SF-39-10) : la signature n'est vérifiable que par le fournisseur,
            // et un bloc de raisonnement retouché est un bloc refusé.
            case AgentContentBlock.Reasoning reasoning -> {
                Map<String, Object> map = new HashMap<>();
                map.put("type", "thinking");
                map.put("thinking", reasoning.text() == null ? "" : reasoning.text());
                if (StringUtils.hasText(reasoning.signature())) {
                    map.put("signature", reasoning.signature());
                }
                yield map;
            }
            case AgentContentBlock.RedactedReasoning redacted -> Map.of(
                    "type", "redacted_thinking", "data", redacted.data() == null ? "" : redacted.data());
            // F-188 / SF-188-01 : rejoué octet pour octet — le fournisseur relit ses propres blocs
            // (contenu chiffré des résultats compris) ; un bloc retouché serait refusé.
            case AgentContentBlock.ServerTool server -> MAPPER.convertValue(server.raw(),
                    new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() { });
            // Média « vu » par le fournisseur (SF-121-15) : bloc `image`/`document` à source Base64.
            // Apparaît surtout imbriqué dans un tool_result, mais reste mappable seul (exhaustivité).
            // F-310 / SF-310-01 : mise aux limites ICI, point de passage unique — une image rangée dans un ruban
            // avant ce correctif est donc réduite à son rejeu, toujours de la même façon (cache).
            case AgentContentBlock.Image original -> switch (AgentImageFitter.fit(original)) {
                case AgentContentBlock.Image image -> Map.of(
                        "type", "image",
                        "source", Map.of("type", "base64", "media_type", image.mediaType(),
                                "data", image.base64Data() == null ? "" : image.base64Data()));
                case AgentContentBlock note -> toApiBlock(note);
            };
            case AgentContentBlock.Document document -> Map.of(
                    "type", "document",
                    "source", Map.of("type", "base64", "media_type", document.mediaType(),
                            "data", document.base64Data() == null ? "" : document.base64Data()));
            case AgentContentBlock.ToolResult result -> {
                Map<String, Object> map = new HashMap<>();
                map.put("type", "tool_result");
                map.put("tool_use_id", result.toolUseId());
                // Multimodal (SF-121-15) : des sous-blocs riches ⇒ `content` TABLEAU (image/document
                // + légende). Sans eux, la forme historique CHAÎNE est conservée à l'identique — aucune
                // régression sur les milliers de résultats texte.
                if (result.blocks() != null && !result.blocks().isEmpty()) {
                    List<Map<String, Object>> content = new ArrayList<>(result.blocks().size());
                    for (AgentContentBlock inner : result.blocks()) {
                        content.add(toApiBlock(inner));
                    }
                    map.put("content", content);
                } else {
                    map.put("content", result.content());
                }
                if (result.isError()) {
                    map.put("is_error", true);
                }
                yield map;
            }
        };
    }

    private AgentTurn toTurn(JsonNode response, Prepared prepared) {
        warnMissingBreakdown(response, prepared);
        return toTurn(response, prepared.model(), prepared.progressUpdates(), prepared.refusal())
                .withDiagnostics(callDiagnostics(response, prepared.body()));
    }

    /**
     * Ce que le fournisseur dit de l'appel (F-276 / SF-276-01) : l'identifiant de sa réponse, la cause
     * de rupture du cache s'il l'a nommée, et le nombre de blocs de raisonnement envoyés. Des types et
     * des nombres — jamais de contenu. {@code cacheMissReason} vaut {@code null} si le diagnostic n'a
     * pas été demandé, {@code none} si rien n'a divergé, {@code pending} si la comparaison courait encore.
     */
    static AgentCallDiagnostics callDiagnostics(JsonNode response, Map<String, Object> body) {
        String reason = null;
        Long missed = null;
        if (body != null && body.containsKey("diagnostics")) {
            JsonNode diagnostics = response == null ? null : response.get("diagnostics");
            if (diagnostics == null || diagnostics.isNull() || !diagnostics.isObject()) {
                reason = "none";
            } else {
                JsonNode cause = diagnostics.get("cache_miss_reason");
                if (cause == null || cause.isNull() || !cause.isObject()) {
                    reason = "pending";
                } else {
                    reason = cause.path("type").asText("inconnue");
                    if (cause.path("cache_missed_input_tokens").isNumber()) {
                        missed = cause.path("cache_missed_input_tokens").asLong();
                    }
                }
            }
        }
        String id = response == null ? null : response.path("id").asText(null);
        return new AgentCallDiagnostics(id, reason, missed, thinkingBlocksSent(body));
    }

    /** Blocs {@code thinking} et {@code redacted_thinking} présents dans les messages envoyés. */
    static int thinkingBlocksSent(Map<String, Object> body) {
        Object messages = body == null ? null : body.get("messages");
        if (!(messages instanceof List<?> list)) {
            return 0;
        }
        int count = 0;
        for (Object message : list) {
            if (message instanceof Map<?, ?> map && map.get("content") instanceof List<?> content) {
                for (Object block : content) {
                    if (block instanceof Map<?, ?> b) {
                        Object type = b.get("type");
                        if ("thinking".equals(type) || "redacted_thinking".equals(type)) {
                            count++;
                        }
                    }
                }
            }
        }
        return count;
    }

    private AgentTurn toTurn(JsonNode response, String requestedModel, boolean progressUpdates,
            java.util.concurrent.atomic.AtomicReference<RefusalSignal> refusalSink) {
        if (response == null || !response.hasNonNull("content")) {
            throw new AIProviderException("Réponse vide du fournisseur IA.");
        }
        // Refus du fournisseur (F-172 / SF-172-01) : HTTP 200, `stop_reason: refusal`. On branche sur
        // le motif, JAMAIS sur `stop_details`, qui peut manquer. La sortie partielle éventuelle (refus
        // en cours de flux) est jetée : elle n'est ni une réponse, ni un appel d'outil à exécuter.
        // Les tokens restent comptés — la partie déjà produite est facturée.
        if ("refusal".equals(response.path("stop_reason").asText(""))) {
            return refusedTurn(response, requestedModel, refusalSink);
        }
        StringBuilder text = new StringBuilder();
        StringBuilder narration = new StringBuilder();
        List<AgentToolCall> toolCalls = new ArrayList<>();
        List<AgentContentBlock> reasoning = new ArrayList<>();
        // Repli côté serveur (F-172 / SF-172-02) : un bloc `fallback` marque chaque bascule d'un
        // modèle qui a refusé vers le suivant. Avant le DERNIER, seuls les blocs `text` sont gardés —
        // les `thinking`/`tool_use` appartiennent à la tentative refusée : les rejouer ferait rejeter
        // le tour suivant, les exécuter appliquerait une décision abandonnée. Le marqueur lui-même
        // est un repère d'audit que le fournisseur ignore : il n'est pas rejoué.
        int boundary = lastFallbackIndex(response.get("content"));
        int index = -1;
        for (JsonNode block : response.get("content")) {
            index++;
            String type = block.path("type").asText("");
            if ("fallback".equals(type)) {
                log.info("Repli côté serveur : {} -> {}.", block.path("from").path("model").asText("?"),
                        block.path("to").path("model").asText("?"));
                continue;
            }
            if (index < boundary && !"text".equals(type)) {
                continue;
            }
            if ("text".equals(type)) {
                text.append(block.path("text").asText(""));
            } else if ("thinking".equals(type)) {
                // Le raisonnement n'est PAS la réponse : il ne rejoint jamais `text`. Il est conservé
                // pour être rejoué au tour suivant, signature comprise (SF-39-10, décision D-L5-3).
                String signature = block.path("signature").asText("");
                String thought = block.path("thinking").asText("");
                reasoning.add(new AgentContentBlock.Reasoning(thought, signature.isEmpty() ? null : signature));
                // Note de progression (F-172 / SF-172-04) : lue AUSSI comme narration, sans que le
                // bloc rejoué change d'un octet.
                if (progressUpdates && !thought.isBlank() && !INTERRUPTED_SENTINEL.equals(thought.strip())) {
                    if (narration.length() > 0) {
                        narration.append("\n\n");
                    }
                    narration.append(thought.strip());
                }
            } else if ("redacted_thinking".equals(type)) {
                reasoning.add(new AgentContentBlock.RedactedReasoning(block.path("data").asText("")));
            } else if (isServerToolBlock(type)) {
                // F-188 / SF-188-01 : la recherche ou la lecture web que le fournisseur a faite pour
                // nous, et son résultat. Gardés À L'IDENTIQUE, dans l'ordre, avec le raisonnement :
                // c'est la preuve de ce que l'agent vient de lire. Les jeter lui faisait conclure,
                // à l'étape suivante, qu'il n'avait rien vérifié — et tout recommencer.
                reasoning.add(new AgentContentBlock.ServerTool(block.deepCopy()));
            } else if ("tool_use".equals(type)) {
                JsonNode input = block.path("input");
                toolCalls.add(new AgentToolCall(
                        block.path("id").asText(""),
                        block.path("name").asText(""),
                        input.isMissingNode() ? MissingNode.getInstance() : input));
            }
        }
        String stopReason = response.path("stop_reason").asText("");
        // F-188 / SF-188-01 : `pause_turn` — le fournisseur a suspendu un tour long d'outils serveur.
        // Ce n'est PAS une fin : la boucle rejoue ce message assistant tel quel pour qu'il reprenne.
        boolean paused = "pause_turn".equals(stopReason);
        boolean finished = !"tool_use".equals(stopReason) && !paused;
        // « Coupé au plafond » n'est pas « terminé » (SF-28-18) : le fournisseur n'attend plus rien de
        // nous, mais sa réponse s'arrête au milieu — souvent avant même le bloc `tool_use` annoncé par
        // la phrase qui précède. La distinguer ici est le seul endroit où l'information existe.
        boolean truncated = "max_tokens".equals(stopReason);
        JsonNode usage = response.path("usage");
        String servedModel = servedModel(response);
        // Les tokens servis par le cache ne sont PAS dans `input_tokens` (SF-39-01, D3). Ne compter
        // que ce champ ferait chuter le VOLUME traité d'environ 90 % sans que rien ne le signale.
        // Ils sont donc additionnés ici — et, depuis F-63 / SF-63-02, portés AUSSI séparément : le
        // volume reste le volume, mais le décompte les facture à leur prix (un dixième du tarif
        // d'entrée en lecture, 1,25× en écriture) au lieu du plein tarif.
        UsageReading reading = readUsage(usage, requestedModel, servedModel);
        int cacheCreation = reading.cacheWrite();
        int cacheRead = reading.cacheRead();
        int inputTokens = reading.fullInput() + cacheCreation + cacheRead;
        int outputTokens = reading.output();
        // Un cache qui ne prend pas ne lève aucune erreur : seuls ces compteurs le disent.
        log.debug("Tour d'agent : {} tokens d'entrée (dont {} écrits en cache, {} lus en cache).",
                inputTokens, cacheCreation, cacheRead);
        if (truncated) {
            logOutputCapStop(response, requestedModel, inputTokens, outputTokens);
        }
        logAppliedContextEdits(response);
        // La recherche web est facturée À LA REQUÊTE (10 $ les mille), en plus des tokens qu'elle
        // rapporte : c'est le seul endroit où le compte existe (F-133 / SF-133-08). Sans lui, un
        // tour qui cherche beaucoup coûte visiblement le prix d'un tour qui ne cherche pas.
        int webSearches = usage.path("server_tool_use").path("web_search_requests").asInt(0);
        return new AgentTurn(text.toString(), toolCalls, finished, inputTokens, outputTokens, truncated,
                reasoning, cacheRead, cacheCreation, webSearches, false, null, servedModel,
                reading.parts(), narration.toString(), droppedThinkingBlocks(response, requestedModel), paused,
                contextEdited(response));
    }

    /**
     * Compte et journalise les blocs de raisonnement que le fournisseur a écartés (F-172 /
     * SF-172-05, D5). Une ligne {@code thinking_dropped=N} par appel concerné, avec ses raisons —
     * {@code prefix_binding_mismatch} (historique modifié) ou {@code model_binding_mismatch}
     * (changement de modèle, attendu après un repli) — et leurs chemins. Ni contenu, ni clé : de quoi
     * compter dans les journaux et décider, après une semaine, s'il faut un historique
     * « append-only ». Un type inconnu est ignoré (le fournisseur en ajoutera).
     */
    private static int droppedThinkingBlocks(JsonNode response, String model) {
        int dropped = 0;
        java.util.Map<String, Integer> byReason = new java.util.TreeMap<>();
        List<String> paths = new ArrayList<>();
        for (JsonNode entry : response.path("input_transformations")) {
            if (!"thinking_dropped".equals(entry.path("type").asText(""))) {
                continue;
            }
            dropped++;
            byReason.merge(entry.path("reason").asText("inconnue"), 1, Integer::sum);
            paths.add(entry.path("path").asText("?"));
        }
        if (dropped > 0) {
            log.info("Raisonnement écarté par le fournisseur : thinking_dropped={} raisons={} chemins={} "
                    + "(modèle={}).", dropped, byReason, paths, model);
        }
        return dropped;
    }

    /**
     * Journal d'un arrêt au plafond de sortie (F-172 / SF-172-07) : de quoi distinguer un emballement
     * du raisonnement caché d'une réponse réellement trop longue. Des nombres et des types de blocs —
     * jamais de contenu.
     */
    private static void logOutputCapStop(JsonNode response, String model, int contextTokens, int outputTokens) {
        List<String> types = new ArrayList<>();
        int reasoningChars = 0;
        int textChars = 0;
        String lastTool = "aucun";
        int lastToolInputChars = 0;
        for (JsonNode block : response.path("content")) {
            String type = block.path("type").asText("?");
            types.add(type);
            if ("thinking".equals(type)) {
                reasoningChars += block.path("thinking").asText("").length();
            } else if ("text".equals(type)) {
                textChars += block.path("text").asText("").length();
            } else if ("tool_use".equals(type) || "server_tool_use".equals(type)) {
                lastTool = block.path("name").asText("?");
                lastToolInputChars = block.path("input").toString().length();
            }
        }
        log.warn("Arrêt au plafond de sortie (stop_reason=max_tokens, modèle={}) : blocs={} raisonnement_car={} "
                + "texte_car={} dernier_outil={}({} car) jetons_sortie={} contexte_entrée={}.", model, types,
                reasoningChars, textChars, lastTool, lastToolInputChars, outputTokens, contextTokens);
    }

    /** Tokens d'un tour, totaux et ventilation par modèle servi (F-172 / SF-172-03). */
    private record UsageReading(int fullInput, int output, int cacheRead, int cacheWrite,
            List<AgentTurn.ModelUsage> parts) {
    }

    /**
     * Lit l'{@code usage} d'une réponse (F-172 / SF-172-03).
     *
     * <p>Quand le fournisseur ventile par tentative ({@code usage.iterations} — un refus suivi d'un
     * repli, par exemple), c'est cette ventilation qui fait foi : le {@code usage} de premier niveau
     * ne couvre que la tentative qui a produit le message, et compter celui-là seul ferait disparaître
     * la tentative refusée, pourtant facturée. Les totaux sont alors la somme des tentatives, et
     * chaque part porte le modèle qui l'a servie.</p>
     *
     * <p>Sans ventilation, une seule part, au modèle servi (à défaut, demandé) : le comptage est
     * strictement celui d'avant.</p>
     */
    private static UsageReading readUsage(JsonNode usage, String requestedModel, String servedModel) {
        JsonNode iterations = usage.path("iterations");
        String single = servedModel != null ? servedModel : requestedModel;
        if (!iterations.isArray() || iterations.isEmpty()) {
            int input = usage.path("input_tokens").asInt(0);
            int output = usage.path("output_tokens").asInt(0);
            int read = usage.path("cache_read_input_tokens").asInt(0);
            int write = usage.path("cache_creation_input_tokens").asInt(0);
            return new UsageReading(input, output, read, write,
                    List.of(new AgentTurn.ModelUsage(single, input, output, read, write, shortCacheWrite(usage))));
        }
        int input = 0;
        int output = 0;
        int read = 0;
        int write = 0;
        List<AgentTurn.ModelUsage> parts = new ArrayList<>(iterations.size());
        for (JsonNode entry : iterations) {
            String model = entry.path("model").asText("");
            if (model.isEmpty()) {
                // Entrée sans modèle : la tentative servie par un repli est au modèle de la réponse,
                // toute autre au modèle demandé.
                model = "fallback_message".equals(entry.path("type").asText("")) ? single : requestedModel;
            }
            AgentTurn.ModelUsage part = new AgentTurn.ModelUsage(model,
                    entry.path("input_tokens").asInt(0), entry.path("output_tokens").asInt(0),
                    entry.path("cache_read_input_tokens").asInt(0),
                    entry.path("cache_creation_input_tokens").asInt(0),
                    // Tentative unique sans sa propre ventilation : celle du premier niveau est la sienne.
                    shortCacheWrite(iterations.size() == 1 && !entry.path("cache_creation").isObject()
                            ? usage : entry));
            parts.add(part);
            input += part.fullPriceInputTokens();
            output += part.outputTokens();
            read += part.cacheReadTokens();
            write += part.cacheWriteTokens();
        }
        return new UsageReading(input, output, read, write, parts);
    }

    /** Écriture de cache <b>réellement facturée</b> à la durée de 5 minutes (F-315 / SF-315-01), 0 si non ventilée. */
    private static int shortCacheWrite(JsonNode usage) {
        return usage.path("cache_creation").path("ephemeral_5m_input_tokens").asInt(0);
    }

    /**
     * Un cache court a été demandé, une écriture est rapportée, mais pas sa durée : le coût est alors compté au tarif
     * long (surévalué, jamais sous-évalué). Dit une fois : la mesure de F-315 ne vaudrait rien sans ce champ.
     */
    private static void warnMissingBreakdown(JsonNode response, Prepared prepared) {
        JsonNode usage = response == null ? null : response.path("usage");
        if (prepared.shortMessageCache() && usage != null && usage.path("cache_creation_input_tokens").asInt(0) > 0
                && !usage.path("cache_creation").isObject() && !usage.path("iterations").isArray()
                && MISSING_BREAKDOWN_LOGGED.compareAndSet(false, true)) {
            log.warn("Écriture de cache rapportée sans sa durée (modèle={}) : comptée au tarif 1 h.", prepared.model());
        }
    }

    /** Position du dernier bloc {@code fallback}, ou {@code -1} (F-172 / SF-172-02). */
    private static int lastFallbackIndex(JsonNode content) {
        int last = -1;
        int index = 0;
        for (JsonNode block : content) {
            if ("fallback".equals(block.path("type").asText(""))) {
                last = index;
            }
            index++;
        }
        return last;
    }

    /**
     * Modèle qui a <b>servi</b> le message (F-172 / SF-172-02) : le champ {@code model} de la
     * réponse. Un tour servi par un modèle de repli — repéré par une entrée {@code fallback_message}
     * dans {@code usage.iterations}, y compris sur un tour « collant » sans bloc {@code fallback} —
     * est journalisé.
     */
    private static String servedModel(JsonNode response) {
        String model = response.path("model").asText("");
        // En flux, `message_start` annonce le modèle de départ : après un repli EN COURS de sortie,
        // c'est le dernier bloc `fallback` qui dit qui a pris la suite.
        JsonNode content = response.path("content");
        int boundary = content.isArray() ? lastFallbackIndex(content) : -1;
        if (boundary >= 0) {
            String target = content.get(boundary).path("to").path("model").asText("");
            if (!target.isEmpty()) {
                model = target;
            }
        }
        for (JsonNode iteration : response.path("usage").path("iterations")) {
            if ("fallback_message".equals(iteration.path("type").asText(""))) {
                log.info("Tour servi par un modèle de repli ({}).", model.isEmpty() ? "?" : model);
                break;
            }
        }
        return model.isEmpty() ? null : model;
    }

    /**
     * Tour <b>refusé</b> par le fournisseur (F-172 / SF-172-01) : fini, sans texte ni outil, avec sa
     * catégorie. Avant cette subfeature, un refus passait pour un tour terminé au texte vide — d'où
     * une réponse vide, sans explication.
     */
    private AgentTurn refusedTurn(JsonNode response, String requestedModel,
            java.util.concurrent.atomic.AtomicReference<RefusalSignal> refusalSink) {
        JsonNode details = response.path("stop_details");
        String category = details.path("category").isTextual() ? details.path("category").asText() : null;
        JsonNode usage = response.path("usage");
        String servedModel = servedModel(response);
        UsageReading reading = readUsage(usage, requestedModel, servedModel);
        int cacheCreation = reading.cacheWrite();
        int cacheRead = reading.cacheRead();
        int inputTokens = reading.fullInput() + cacheCreation + cacheRead;
        int outputTokens = reading.output();
        // Pourquoi le repli serveur n'a pas servi (F-172 / SF-172-08) : `recommended_model` n'est posé
        // que si la tentative de repli N'A PAS PU être faite (cible limitée/surchargée) ; un bloc
        // `fallback` ou une entrée `fallback_message` disent qu'elle a eu lieu (et a refusé aussi).
        String recommended = details.path("recommended_model").isTextual()
                && !details.path("recommended_model").asText().isBlank()
                ? details.path("recommended_model").asText().trim() : null;
        JsonNode iterations = usage.path("iterations");
        int iterationCount = iterations.isArray() ? iterations.size() : 0;
        boolean fallbackBlock = response.path("content").isArray() && lastFallbackIndex(response.path("content")) >= 0;
        boolean fallbackMessage = false;
        for (JsonNode iteration : iterations) {
            if ("fallback_message".equals(iteration.path("type").asText(""))) {
                fallbackMessage = true;
            }
        }
        // Ni le contenu, ni l'explication : seulement de quoi compter et classer les refus.
        log.warn("Tour d'agent refusé par le fournisseur (stop_reason=refusal, catégorie={}, modèle={}, servi={}, "
                + "recommended_model={}, iterations={}, bloc_fallback={}, fallback_message={}).",
                category == null ? "non précisée" : category, response.path("model").asText("?"),
                servedModel == null ? "?" : servedModel, recommended == null ? "aucun" : recommended,
                iterationCount, fallbackBlock, fallbackMessage);
        if (refusalSink != null) {
            refusalSink.set(new RefusalSignal(category, recommended, fallbackBlock || fallbackMessage));
        }
        return new AgentTurn("", List.of(), true, inputTokens, outputTokens, false, List.of(),
                cacheRead, cacheCreation, usage.path("server_tool_use").path("web_search_requests").asInt(0),
                true, category, servedModel, reading.parts());
    }

    /**
     * Journalise les éditions de contexte réellement appliquées par le fournisseur
     * (F-39 / SF-39-12). Comme pour le cache, une édition ne lève aucune erreur : sans ces
     * compteurs, rien ne dirait si le mécanisme a servi, ni ce qu'il a fait gagner.
     */
    private void logAppliedContextEdits(JsonNode response) {
        if (!log.isDebugEnabled()) {
            return;
        }
        for (JsonNode edit : response.path("context_management").path("applied_edits")) {
            // Rendue telle quelle : un type inconnu d'une version future se lit encore.
            log.debug("Édition de contexte appliquée : {}", edit);
        }
    }

    /**
     * Vrai si le fournisseur a réellement écarté des résultats d'outils pour cet appel (F-229 /
     * SF-229-01) : ce qu'il a mis en cache n'est alors plus le ruban envoyé, et le tour suivant le
     * réécrira. Une édition rapportée sans compteurs compte comme appliquée ; une édition à compteurs
     * nuls, non.
     */
    static boolean contextEdited(JsonNode response) {
        for (JsonNode edit : response.path("context_management").path("applied_edits")) {
            JsonNode tools = edit.path("cleared_tool_uses");
            JsonNode tokens = edit.path("cleared_input_tokens");
            if ((tools.isMissingNode() && tokens.isMissingNode()) || tools.asInt(0) > 0 || tokens.asInt(0) > 0) {
                return true;
            }
        }
        return false;
    }

    /** Clé BYOK fournie pour l'appel, sinon clé plateforme. Jamais journalisée. */
    private String resolveApiKey(String overrideApiKey) {
        if (StringUtils.hasText(overrideApiKey)) {
            return overrideApiKey;
        }
        return properties.apiKey();
    }
}
