package fr.claudegateway.agent;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Stub scriptable d'{@link AiAgentProvider} pour les tests : renvoie une séquence prédéfinie de tours,
 * sans réseau. On empile des tours (appels d'outils) puis un tour final (texte).
 */
public class StubAiAgentProvider implements AiAgentProvider {

    private final ObjectMapper mapper = new ObjectMapper();
    private final Deque<AgentTurn> script = new ArrayDeque<>();
    private int idSeq = 0;
    public volatile AgentTurnRequest lastRequest;
    /**
     * La conversation telle qu'elle est partie à <b>chaque</b> appel, figée au moment de l'appel
     * (F-84 / SF-84-06) : {@link #lastRequest} porte la liste vivante de la boucle, qui continue de
     * grandir après l'appel — elle ne peut pas dire à quelle étape un message est apparu.
     */
    public final List<String> messageSnapshots =
            java.util.Collections.synchronizedList(new ArrayList<>());
    /**
     * Les messages de <b>chaque</b> appel, figés au moment de l'appel (F-229 / SF-229-01) : le ruban
     * réellement parti, bloc par bloc, pour comparer deux tours ou deux réglages à l'identique.
     */
    public final List<List<AgentMessage>> requestSnapshots =
            java.util.Collections.synchronizedList(new ArrayList<>());
    /** La consigne système de chaque appel (F-305 / SF-305-02). */
    public final List<String> systemSnapshots = java.util.Collections.synchronizedList(new ArrayList<>());
    /** Tous les noms d'outils offerts, tous appels confondus — pour vérifier ce qu'a vu une sous-boucle. */
    public final java.util.Set<String> toolNamesSeen = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /**
     * Panoplie offerte à <b>chaque</b> appel, dans l'ordre (F-39 / SF-39-20). L'ensemble agrégé
     * {@link #toolNamesSeen} ne sait dire que ce qui a été offert <i>quelque part</i> : il ne
     * distingue pas la boucle principale de sa sous-boucle, et ne peut donc porter qu'une assertion
     * négative — laquelle reste vraie sur une panoplie vide. C'est exactement ce qui a laissé
     * l'exploration se retrouver avec un seul outil sans qu'aucun test bronche.
     */
    public final List<List<String>> toolBelts =
            java.util.Collections.synchronizedList(new ArrayList<>());
    /**
     * Réglage de raisonnement de <b>chaque</b> appel, dans l'ordre (F-118 / SF-118-01). {@link
     * #lastRequest} ne porte que le dernier ; l'effort adaptatif se prouve en comparant le premier
     * tour (effort normal) aux étapes de continuation (effort réduit).
     */
    /**
     * Niveau d'effort <b>effectif</b> de chaque appel (F-134 / SF-134-05) : le réglage de la
     * requête, corrigé par la dernière consigne glissée dans la conversation. Depuis que l'effort
     * voyage par message, c'est cette suite — et non {@link #reasoningSnapshots} — qui dit ce que
     * le modèle a réellement reçu.
     */
    public final List<String> effectiveEfforts = new java.util.ArrayList<>();
    /** F-276 / SF-276-01 : la réponse précédente annoncée par chaque requête ({@code null} = aucune). */
    public final List<String> previousResponseIds = java.util.Collections.synchronizedList(new ArrayList<>());
    private int responseSeq = 0;

    public final List<AgentReasoning> reasoningSnapshots =
            java.util.Collections.synchronizedList(new ArrayList<>());

    /**
     * F-116 / SF-116-01 : quand il est vrai, la variante streamée découpe le texte de chaque tour en
     * <b>deltas</b> (mot à mot), comme le ferait le flux SSE du fournisseur. Faux par défaut : les
     * tests existants passent alors par la variante par défaut de l'interface (aucun delta), et le
     * comportement historique est préservé.
     */
    public volatile boolean emitTextDeltas = false;

    /**
     * F-117 / SF-117-02 : nombre d'appels au fournisseur qui doivent lever
     * {@link AgentPromptTooLongException} avant de servir le script — pour simuler un contexte qui
     * déborde la fenêtre du modèle, et vérifier que la boucle compacte puis relance au lieu d'échouer.
     */
    private volatile int throwPromptTooLongTimes = 0;

    /** Fait lever {@link AgentPromptTooLongException} sur les {@code times} prochains appels. */
    public void enqueuePromptTooLong(int times) {
        this.throwPromptTooLongTimes = times;
    }

    /**
     * F-117 / SF-117-08 : nombre d'appels au fournisseur qui doivent lever
     * {@link AgentMalformedRequestException} avant de servir le script — pour simuler une séquence de
     * messages invalide (400 {@code invalid_request}) et vérifier que la boucle réassainit puis
     * relance au lieu d'échouer en {@code provider_error}.
     */
    private volatile int throwMalformedTimes = 0;

    /** F-310 / SF-310-01 : appels qui lèvent {@link AgentImageRejectedException} avant de servir le script. */
    private volatile int throwImageRejectedTimes = 0;

    /** Fait lever {@link AgentImageRejectedException} sur les {@code times} prochains appels. */
    public void enqueueImageRejected(int times) {
        this.throwImageRejectedTimes = times;
    }

    /** Fait lever {@link AgentMalformedRequestException} sur les {@code times} prochains appels. */
    public void enqueueMalformedRequest(int times) {
        this.throwMalformedTimes = times;
    }

    /**
     * F-172 / SF-172-07 : prochain appel qui lève {@link AgentRunawayException} — le fournisseur a
     * coupé deux emballements de suite ; porte l'usage des deux appels coupés.
     */
    private volatile AgentRunawayException nextRunaway;

    /** Fait lever un double emballement au prochain appel, avec cet usage. */
    public void enqueueRunawayTwice(int inputTokens, int outputTokens) {
        this.nextRunaway = new AgentRunawayException("emballement (simulé)", inputTokens, outputTokens, 0, 0);
    }

    public void reset() {
        script.clear();
        lastRequest = null;
        messageSnapshots.clear();
        requestSnapshots.clear();
        systemSnapshots.clear();
        duringTurn = null;
        toolNamesSeen.clear();
        toolBelts.clear();
        reasoningSnapshots.clear();
        effectiveEfforts.clear();
        emitTextDeltas = false;
        throwPromptTooLongTimes = 0;
        throwMalformedTimes = 0;
        throwImageRejectedTimes = 0;
        nextRunaway = null;
        idSeq = 0;
        previousResponseIds.clear();
        responseSeq = 0;
    }

    /** Empile un tour « appel d'outil » (input clé/valeur). */
    public void enqueueToolCall(String toolName, String... kv) {
        ObjectNode input = mapper.createObjectNode();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            input.put(kv[i], kv[i + 1]);
        }
        List<AgentToolCall> calls = new ArrayList<>();
        calls.add(new AgentToolCall("tool_" + (idSeq++), toolName, input));
        script.add(new AgentTurn("", calls, false, 5, 5));
    }

    /**
     * Empile un tour portant <b>plusieurs</b> appels du même outil, chacun avec sa commande. C'est
     * la seule forme où un poste peut décrocher <b>puis revenir</b> sans que le fournisseur soit
     * rappelé entre les deux — le cas qui distingue « le dernier appel fait foi » (F-93 /
     * SF-93-04) de l'arrêt net (F-161 / SF-161-02).
     */
    public void enqueueToolCalls(String toolName, String key, String... values) {
        List<AgentToolCall> calls = new ArrayList<>();
        for (String value : values) {
            ObjectNode input = mapper.createObjectNode();
            input.put(key, value);
            calls.add(new AgentToolCall("tool_" + (idSeq++), toolName, input));
        }
        script.add(new AgentTurn("", calls, false, 5, 5));
    }

    /**
     * Empile un tour « appel d'outil » portant en plus un <b>texte d'assistant</b> (F-119 /
     * SF-119-01) : c'est la forme utile pour tester une auto-contradiction dans le texte d'un tour
     * qui enchaîne pourtant un outil (une continuation, pas une réponse finale).
     */
    public void enqueueToolCallWithText(String text, String toolName, String... kv) {
        ObjectNode input = mapper.createObjectNode();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            input.put(kv[i], kv[i + 1]);
        }
        List<AgentToolCall> calls = new ArrayList<>();
        calls.add(new AgentToolCall("tool_" + (idSeq++), toolName, input));
        script.add(new AgentTurn(text, calls, false, 5, 5));
    }

    /**
     * Empile un tour « appel d'outil » dont la narration est arrivée en <b>note de progression</b>
     * (F-172 / SF-172-04) : aucun bloc texte, la note vit dans un bloc de raisonnement signé.
     */
    public void enqueueToolCallWithNarration(String narration, String toolName, String... kv) {
        ObjectNode input = mapper.createObjectNode();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            input.put(kv[i], kv[i + 1]);
        }
        List<AgentToolCall> calls = new ArrayList<>();
        calls.add(new AgentToolCall("tool_" + (idSeq++), toolName, input));
        script.add(new AgentTurn("", calls, false, 5, 5, false,
                List.of(new AgentContentBlock.Reasoning(narration, "sig-progress")), 0, 0, 0, false, null,
                null, List.of(), narration));
    }

    /** Empile un tour tel quel (F-188 / SF-188-01 : blocs d'outils serveur, pause du fournisseur). */
    public void enqueueTurn(AgentTurn turn) {
        script.add(turn);
    }

    /**
     * Empile un tour « appel d'outil » précédé de <b>blocs de raisonnement signés</b> (F-39 /
     * SF-39-10) : c'est la forme que rend le fournisseur quand le raisonnement est actif, et celle
     * que la boucle doit remettre en tête du message assistant rejoué.
     */
    public void enqueueToolCallWithReasoning(String toolName, String signature, String... kv) {
        ObjectNode input = mapper.createObjectNode();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            input.put(kv[i], kv[i + 1]);
        }
        List<AgentToolCall> calls = new ArrayList<>();
        calls.add(new AgentToolCall("tool_" + (idSeq++), toolName, input));
        script.add(new AgentTurn("je regarde", calls, false, 5, 5, false,
                List.of(new AgentContentBlock.Reasoning("", signature))));
    }

    /**
     * Empile un tour « appel d'outil » dont un argument est une <b>structure JSON</b> (tableau ou
     * objet) — ce que la forme clé/valeur ne sait pas exprimer.
     */
    public void enqueueToolCallWithJson(String toolName, String key, String json) {
        ObjectNode input = mapper.createObjectNode();
        try {
            input.set(key, mapper.readTree(json));
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            input.put(key, json); // JSON invalide : on l'envoie tel quel, c'est le cas à tester.
        }
        List<AgentToolCall> calls = new ArrayList<>();
        calls.add(new AgentToolCall("tool_" + (idSeq++), toolName, input));
        script.add(new AgentTurn("", calls, false, 5, 5));
    }

    /**
     * Empile un tour « appel d'outil » <b>sans identifiant</b> : certains fournisseurs peuvent
     * renvoyer un {@code tool_use} sans id exploitable, et la boucle doit alors en fabriquer un
     * (F-38 / SF-38-05, contrat de messages §1).
     */
    /**
     * Empile un tour « appel d'outil » dont l'entrée <b>entière</b> est un objet JSON — la seule
     * forme utilisable pour un outil à plusieurs champs structurés (F-89 / SF-89-02).
     */
    public void enqueueToolCallWithObject(String toolName, String json) {
        try {
            List<AgentToolCall> calls = new ArrayList<>();
            calls.add(new AgentToolCall("tool_" + (idSeq++), toolName,
                    (ObjectNode) mapper.readTree(json)));
            script.add(new AgentTurn("", calls, false, 5, 5));
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            throw new IllegalArgumentException("JSON de test invalide", ex);
        }
    }

    public void enqueueToolCallWithoutId(String toolName) {
        List<AgentToolCall> calls = new ArrayList<>();
        calls.add(new AgentToolCall(null, toolName, mapper.createObjectNode()));
        script.add(new AgentTurn("", calls, false, 5, 5));
    }

    /**
     * Empile un tour <b>tronqué</b> (SF-28-18) : le fournisseur a coupé la réponse au plafond de
     * sortie. Le tour porte un texte d'intention <b>et</b> un appel d'outil, comme le fait l'API dans
     * ce cas — la boucle doit refuser d'exécuter ce dernier.
     */
    public void enqueueTruncated(String text, String toolName) {
        List<AgentToolCall> calls = new ArrayList<>();
        calls.add(new AgentToolCall("tool_" + (idSeq++), toolName, mapper.createObjectNode()));
        script.add(new AgentTurn(text, calls, true, 5, 5, true));
    }

    /**
     * Empile un tour <b>refusé</b> par le fournisseur (F-172 / SF-172-01). Il porte volontairement un
     * appel d'outil : la boucle ne doit pas l'exécuter, même si un fournisseur oubliait de le jeter.
     */
    public void enqueueRefusal(String category, String toolName) {
        List<AgentToolCall> calls = new ArrayList<>();
        calls.add(new AgentToolCall("tool_" + (idSeq++), toolName, mapper.createObjectNode()));
        script.add(new AgentTurn("début de réponse", calls, true, 5, 5, false, List.of(), 0, 0, 0,
                true, category));
    }

    /**
     * Empile un tour final servi en partie par un <b>modèle de repli</b> (F-172 / SF-172-03) :
     * 10 tokens d'entrée / 0 de sortie refusés par le modèle demandé, 20 / 8 servis par
     * {@code fallbackModel}.
     */
    public void enqueueFinalServedByFallback(String text, String requestedModel, String fallbackModel) {
        script.add(new AgentTurn(text, List.of(), true, 30, 8, false, List.of(), 0, 0, 0, false, null,
                fallbackModel, List.of(new AgentTurn.ModelUsage(requestedModel, 10, 0, 0, 0),
                        new AgentTurn.ModelUsage(fallbackModel, 20, 8, 0, 0))));
    }

    /** Empile un tour final <b>sans aucun texte</b> : le tour n'a rien produit (SF-28-18). */
    public void enqueueEmptyFinal() {
        script.add(new AgentTurn("", List.of(), true, 5, 5));
    }

    /** Empile le tour final (réponse texte, stop). */
    public void enqueueFinal(String text) {
        script.add(new AgentTurn(text, List.of(), true, 5, 5));
    }

    /**
     * Tour final dont l'entrée est majoritairement servie par le cache (F-63 / SF-63-02).
     * {@code inputTokens} porte, comme chez le fournisseur, le total <b>traité</b> : la ventilation
     * s'y ajoute sans rien en retirer.
     */
    public void enqueueFinalServedByCache(String text, int inputTokens, int outputTokens,
            int cacheReadTokens, int cacheWriteTokens) {
        script.add(new AgentTurn(text, List.of(), true, inputTokens, outputTokens, false, List.of(),
                cacheReadTokens, cacheWriteTokens));
    }

    /**
     * Empile un tour « appel d'outil » à la <b>consommation choisie</b> (F-39 / SF-39-15) : le
     * plafond de consommation d'un message se teste sur des itérations dont on connaît le poids.
     */
    public void enqueueToolCallCosting(String toolName, int inputTokens, int outputTokens) {
        List<AgentToolCall> calls = new ArrayList<>();
        calls.add(new AgentToolCall("tool_" + (idSeq++), toolName, mapper.createObjectNode()));
        script.add(new AgentTurn("", calls, false, inputTokens, outputTokens));
    }

    /** Nombre de tours encore en attente : dit ce que la boucle n'a PAS consommé. */
    public int remaining() {
        return script.size();
    }

    /**
     * Action jouée <b>une seule fois</b>, au premier appel du fournisseur : c'est le moyen de
     * simuler ce qui arrive PENDANT un tour — un dépôt de précision, un clic — plutôt qu'avant.
     */
    public void onTurn(Runnable action) {
        this.duringTurn = action;
    }

    private volatile Runnable duringTurn;

    /**
     * F-121 / SF-121-15 : le stub simule un fournisseur <b>capable de vision</b> — mêmes types que la
     * production —, pour que la boucle pose bien un bloc {@code image}/{@code document} sur une lecture
     * multimodale. Provider-First : sans cette déclaration, la boucle retomberait sur une note texte.
     */
    @Override
    public java.util.Set<String> supportedMediaTypes() {
        return java.util.Set.of("image/png", "image/jpeg", "image/gif", "image/webp",
                "application/pdf");
    }

    @Override
    public AgentTurn nextTurn(AgentTurnRequest request) {
        this.lastRequest = request;
        previousResponseIds.add(request.previousResponseId());
        messageSnapshots.add(String.valueOf(request.messages()));
        requestSnapshots.add(new ArrayList<>(request.messages()));
        systemSnapshots.add(request.system());
        reasoningSnapshots.add(request.reasoning());
        // Le niveau EFFECTIF : celui de la requête, sauf si une consigne glissée dans la
        // conversation l'a changé depuis (F-134 / SF-134-05). C'est lui qui gouverne la réponse,
        // et donc lui que les tests de F-118 / F-119 doivent vérifier — le véhicule, non.
        String effective = request.reasoning() == null ? null : request.reasoning().effort();
        for (AgentMessage message : request.messages()) {
            if (message.isEffortDirective()) {
                effective = message.effort();
            }
        }
        effectiveEfforts.add(effective);
        if (throwPromptTooLongTimes > 0) {
            throwPromptTooLongTimes--;
            throw new AgentPromptTooLongException("prompt too long (simulé)");
        }
        if (throwImageRejectedTimes > 0) {
            throwImageRejectedTimes--;
            throw new AgentImageRejectedException("image dimensions (simulé)");
        }
        if (throwMalformedTimes > 0) {
            throwMalformedTimes--;
            throw new AgentMalformedRequestException("invalid_request : messages roles (simulé)");
        }
        if (nextRunaway != null) {
            AgentRunawayException runaway = nextRunaway;
            nextRunaway = null;
            throw runaway;
        }
        Runnable action = duringTurn;
        if (action != null) {
            duringTurn = null;
            action.run();
        }
        List<String> belt = new ArrayList<>();
        if (request.tools() != null) {
            request.tools().forEach(tool -> {
                toolNamesSeen.add(tool.name());
                belt.add(tool.name());
            });
        }
        toolBelts.add(List.copyOf(belt));
        AgentTurn next = script.poll();
        if (next == null) {
            // Script épuisé : renvoyer un tour final par défaut (évite une boucle infinie en test).
            next = new AgentTurn("(fin)", List.of(), true, 1, 1);
        }
        // F-276 / SF-276-01 : chaque réponse a un identifiant, comme chez le fournisseur.
        return next.diagnostics().responseId() != null ? next
                : next.withDiagnostics(new AgentCallDiagnostics("resp_" + (++responseSeq),
                        next.diagnostics().cacheMissReason(), next.diagnostics().cacheMissedTokens(),
                        next.diagnostics().thinkingReplayed()));
    }

    /**
     * Variante streamée (F-116 / SF-116-01) : quand {@link #emitTextDeltas} est actif, découpe le
     * texte du tour en deltas (mot à mot) poussés dans {@code textListener}, puis renvoie <b>le même</b>
     * {@link AgentTurn}. Sinon, comportement par défaut de l'interface (aucun delta).
     */
    @Override
    public AgentTurn nextTurn(AgentTurnRequest request, AgentTextListener textListener) {
        AgentTurn turn = nextTurn(request);
        if (emitTextDeltas && textListener != null) {
            String text = turn.text();
            if (text != null && !text.isEmpty()) {
                // Découpe qui conserve les espaces : « je regarde » -> [« je », « regarde »].
                for (String piece : text.split("(?<= )")) {
                    textListener.onTextDelta(piece);
                }
            }
        }
        return turn;
    }
}
