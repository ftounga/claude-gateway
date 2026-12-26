package fr.claudegateway.agent;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Capacités de l'API du fournisseur que la boucle d'agent <b>relaie</b>, modèle par modèle
 * (F-172). Provider-First : le repli sur refus est fourni par le fournisseur, on l'active plutôt
 * que de le réécrire.
 *
 * <p>Chaque capacité est attachée à une <b>liste de modèles</b> : un modèle qui ne la connaît pas
 * reçoit une requête strictement inchangée — la sous-boucle d'exploration sur Sonnet 5 (D4), les
 * appels utilitaires sur Haiku. La liste vit en configuration, pour suivre le catalogue du
 * fournisseur sans livraison.</p>
 *
 * <p>Pas de constructeur de commodité : un second constructeur rendrait la liaison de
 * configuration ambiguë et le contexte refuserait de démarrer. Les tests passent par
 * {@link #defaults()}.</p>
 *
 * @param fallbacks      coupe-circuit du repli côté serveur (F-172 / SF-172-02, décision D1) —
 *                       {@code APP_ATELIER_FALLBACKS}, défaut {@code true}
 * @param fallbackModels modèles pour lesquels la requête porte {@code fallbacks: "default"}
 * @param progressUpdateModels modèles qui écrivent leur narration entre deux outils dans des blocs
 *                       {@code thinking} de progression (F-172 / SF-172-04) : la requête leur
 *                       demande {@code display: "updates"}
 * @param streamedMaxTokens   plafond de sortie d'un appel <b>en flux</b> (F-172 / SF-172-05), défaut
 *                       32 768. Les appels non streamés gardent {@code agent-max-tokens} : plus long,
 *                       un appel non streamé dépasserait le délai HTTP
 * @param escalatedMaxTokens  plafond d'un appel en flux à l'effort {@code xhigh} ou {@code max},
 *                       défaut 65 536 — c'est là que le raisonnement est le plus long
 * @param explicitEffortModels modèles dont l'effort par défaut du fournisseur n'est pas {@code high}
 *                       (Opus 5.5 : {@code medium}) : un appel qui n'en précise aucun part avec
 *                       {@code defaultEffort}
 * @param defaultEffort  effort posé sur ces appels, défaut {@code high} (le défaut d'Opus 5) : la
 *                       bascule ne baisse pas le raisonnement en silence
 * @param bindingControlModels modèles dont les blocs de raisonnement sont liés à la conversation
 *                       (D5) : la requête pose {@code prefix_mismatch_behavior: "drop_block"}, et
 *                       chaque bloc perdu est compté
 * @param runawayEnabled coupe-circuit de la coupure d'emballement (F-172 / SF-172-07) —
 *                       {@code APP_AGENT_RUNAWAY_ENABLED}, défaut {@code true}
 * @param runawayTokens  jetons produits sans rien de visible au-delà desquels un appel en flux est
 *                       coupé puis relancé une fois, défaut 16 000 (au-dessus du p99 des appels
 *                       réussis, 14 917 ; sous le plafond de 32 768)
 * @param runawayTokensPerSecond débit servant à estimer, en cours de flux, la sortie d'un raisonnement
 *                       caché (le flux ne la rapporte qu'à la fin), défaut 150 — le débit mesuré des
 *                       emballements
 * @param refusalRetry   coupe-circuit de la relance client sur refus non replié (F-172 / SF-172-08) —
 *                       {@code APP_AGENT_REFUSAL_RETRY}, défaut {@code true}
 * @param refusalRetryModel modèle de la relance quand le fournisseur n'en recommande aucun
 *                       ({@code stop_details.recommended_model} absent), défaut {@code claude-opus-4-8}
 * @param messageCacheTtl durée de cache des MESSAGES de la boucle du terminal (F-315 / SF-315-01) —
 *                       {@code APP_AGENT_MESSAGE_CACHE_TTL} : {@code 5m} (défaut, écriture à 1,25× l'entrée) ou
 *                       {@code 1h} (retour arrière, 2×). Toute autre valeur vaut {@code 1h}. Les outils et la
 *                       consigne restent en 1 h dans les deux cas
 */
@ConfigurationProperties(prefix = "app.agent.api-features")
public record AgentApiFeaturesProperties(
        Boolean fallbacks,
        List<String> fallbackModels,
        List<String> progressUpdateModels,
        Integer streamedMaxTokens,
        Integer escalatedMaxTokens,
        List<String> explicitEffortModels,
        String defaultEffort,
        List<String> bindingControlModels,
        Boolean runawayEnabled,
        Integer runawayTokens,
        Integer runawayTokensPerSecond,
        Boolean refusalRetry,
        String refusalRetryModel,
        Boolean cacheDiagnostics,
        String messageCacheTtl) {

    static final String SHORT_CACHE_TTL = "5m";
    static final String LONG_CACHE_TTL = "1h";
    static final int DEFAULT_STREAMED_MAX_TOKENS = 32_768;
    static final int DEFAULT_ESCALATED_MAX_TOKENS = 65_536;
    static final String DEFAULT_EFFORT = "high";
    static final int DEFAULT_RUNAWAY_TOKENS = 16_000;
    static final int DEFAULT_RUNAWAY_TOKENS_PER_SECOND = 150;
    static final String DEFAULT_REFUSAL_RETRY_MODEL = "claude-opus-4-8";
    static final List<String> DEFAULT_EXPLICIT_EFFORT_MODELS = List.of("claude-opus-5-5");
    static final List<String> DEFAULT_BINDING_CONTROL_MODELS = List.of("claude-opus-5-5", "claude-fable-5-1");

    /** Modèles à notes de progression (doc fournisseur, relevé du 2026-10-02). */
    static final List<String> DEFAULT_PROGRESS_UPDATE_MODELS =
            List.of("claude-opus-5-5", "claude-fable-5-1", "claude-fable-5", "claude-sonnet-5-5");

    /** Modèles qui acceptent le repli {@code "default"} (doc fournisseur, relevé du 2026-10-02). */
    static final List<String> DEFAULT_FALLBACK_MODELS =
            List.of("claude-opus-5-5", "claude-opus-5", "claude-fable-5-1", "claude-fable-5");

    public AgentApiFeaturesProperties {
        fallbacks = fallbacks == null ? Boolean.TRUE : fallbacks;
        fallbackModels = fallbackModels == null ? DEFAULT_FALLBACK_MODELS : List.copyOf(fallbackModels);
        progressUpdateModels = progressUpdateModels == null
                ? DEFAULT_PROGRESS_UPDATE_MODELS
                : List.copyOf(progressUpdateModels);
        streamedMaxTokens = streamedMaxTokens == null || streamedMaxTokens <= 0
                ? DEFAULT_STREAMED_MAX_TOKENS : streamedMaxTokens;
        escalatedMaxTokens = escalatedMaxTokens == null || escalatedMaxTokens <= 0
                ? DEFAULT_ESCALATED_MAX_TOKENS : escalatedMaxTokens;
        explicitEffortModels = explicitEffortModels == null
                ? DEFAULT_EXPLICIT_EFFORT_MODELS : List.copyOf(explicitEffortModels);
        defaultEffort = defaultEffort == null || defaultEffort.isBlank() ? DEFAULT_EFFORT : defaultEffort.trim();
        bindingControlModels = bindingControlModels == null
                ? DEFAULT_BINDING_CONTROL_MODELS : List.copyOf(bindingControlModels);
        runawayEnabled = runawayEnabled == null ? Boolean.TRUE : runawayEnabled;
        runawayTokens = runawayTokens == null || runawayTokens <= 0 ? DEFAULT_RUNAWAY_TOKENS : runawayTokens;
        runawayTokensPerSecond = runawayTokensPerSecond == null || runawayTokensPerSecond <= 0
                ? DEFAULT_RUNAWAY_TOKENS_PER_SECOND : runawayTokensPerSecond;
        refusalRetry = refusalRetry == null ? Boolean.TRUE : refusalRetry;
        refusalRetryModel = refusalRetryModel == null || refusalRetryModel.isBlank()
                ? DEFAULT_REFUSAL_RETRY_MODEL : refusalRetryModel.trim();
        cacheDiagnostics = cacheDiagnostics == null ? Boolean.TRUE : cacheDiagnostics;
        messageCacheTtl = messageCacheTtl == null || messageCacheTtl.isBlank()
                || SHORT_CACHE_TTL.equalsIgnoreCase(messageCacheTtl.trim()) ? SHORT_CACHE_TTL : LONG_CACHE_TTL;
    }

    /** Réglages par défaut — ceux d'un environnement qui ne configure rien. */
    public static AgentApiFeaturesProperties defaults() {
        return new AgentApiFeaturesProperties(null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null);
    }

    /** Vrai si la requête vers ce modèle doit porter le repli côté serveur. */
    public boolean fallbacksFor(String model) {
        return Boolean.TRUE.equals(fallbacks) && listed(fallbackModels, model);
    }

    /** Vrai si la requête vers ce modèle doit demander les notes de progression (SF-172-04). */
    public boolean progressUpdatesFor(String model) {
        return listed(progressUpdateModels, model);
    }

    /** Vrai si un appel sans effort vers ce modèle doit recevoir {@link #defaultEffort()} (SF-172-05). */
    public boolean explicitEffortFor(String model) {
        return listed(explicitEffortModels, model);
    }

    /** Vrai si la requête vers ce modèle pose le contrôle de liaison du raisonnement (D5). */
    public boolean bindingControlsFor(String model) {
        return listed(bindingControlModels, model);
    }

    /**
     * Vrai si un appel en flux plafonné à {@code maxTokens} doit être surveillé (SF-172-07) : le
     * coupe-circuit est ouvert et le plafond laisse la place de dépasser le seuil.
     */
    public boolean runawayWatchFor(int maxTokens) {
        return Boolean.TRUE.equals(runawayEnabled) && maxTokens > runawayTokens;
    }

    /**
     * Vrai si un refus de ce modèle peut être relancé côté client (F-172 / SF-172-08) : coupe-circuit
     * ouvert et modèle à classifieurs — c'est-à-dire listé pour le repli serveur. Indépendant du
     * coupe-circuit du repli serveur lui-même : la relance est le plancher quand celui-ci n'a pas servi.
     */
    public boolean refusalRetryFor(String model) {
        return Boolean.TRUE.equals(refusalRetry) && listed(fallbackModels, model);
    }

    /**
     * Diagnostic de cache du fournisseur à chaque appel (F-276 / SF-276-01). Coupe-circuit sans
     * livraison : {@code APP_AGENT_CACHE_DIAGNOSTICS=false} rend la requête d'avant.
     */
    public boolean cacheDiagnosticsEnabled() {
        return Boolean.TRUE.equals(cacheDiagnostics);
    }

    /** Vrai si les messages d'une conversation aux appels rapprochés vont en cache court (F-315 / SF-315-01). */
    public boolean shortMessageCache() {
        return SHORT_CACHE_TTL.equals(messageCacheTtl);
    }

    static boolean listed(List<String> models, String model) {
        return model != null && models.contains(model.trim());
    }
}
