package fr.claudegateway.atelier.decisions;

import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import fr.claudegateway.shared.jobs.AsyncJobQueue;
import jakarta.annotation.PreDestroy;

/**
 * <b>La fin d'un tour confie l'échange au relevé des décisions</b> (F-311 / SF-311-01) : une soumission en mémoire, un
 * fil de remise l'inscrit dans la file durable. Ne lève jamais, ne bloque jamais.
 */
@Component
public class DecisionNotesEnqueuer {

    private static final Logger log = LoggerFactory.getLogger(DecisionNotesEnqueuer.class);
    static final int MAX_HANDOFF = 1_000;
    /** Recul croissant de la file : 8 essais couvrent environ une demi-heure de panne du fournisseur. */
    static final int MAX_ATTEMPTS = 8;

    private final AsyncJobQueue queue;
    private final DecisionNotesProperties properties;
    private final ExecutorService handoff;

    public DecisionNotesEnqueuer(AsyncJobQueue queue, DecisionNotesProperties properties) {
        this.queue = queue;
        this.properties = properties;
        this.handoff = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(MAX_HANDOFF),
                runnable -> {
                    Thread thread = new Thread(runnable, "decision-notes-handoff");
                    thread.setDaemon(true);
                    return thread;
                }, (runnable, executor) -> log.warn("Relevé des décisions : file de remise pleine, échange non relu"));
    }

    /** Confie l'échange que clôt cette réponse. */
    public void afterTurn(UUID userId, UUID workspaceId, UUID messageId) {
        if (!properties.isEnabled() || userId == null || workspaceId == null || messageId == null) {
            return;
        }
        try {
            handoff.execute(() -> queue.enqueue(new AsyncJobQueue.Request(userId, DecisionDetectJobHandler.KIND, 100,
                    messageId.toString(), null, MAX_ATTEMPTS)));
        } catch (RuntimeException e) {
            log.warn("Relevé des décisions : remise impossible ({})", e.getClass().getSimpleName());
        }
    }

    @PreDestroy
    void stop() {
        handoff.shutdown();
    }
}
