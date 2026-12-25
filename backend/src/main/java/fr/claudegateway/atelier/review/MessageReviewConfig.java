package fr.claudegateway.atelier.review;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Les fils du relecteur (F-313 / SF-313-01) : dédiés, peu nombreux, démons. La file est bornée ; pleine, elle refuse,
 * et la relecture s'inscrit « non relue » plutôt que de peser sur le tour.
 */
@Configuration
@EnableConfigurationProperties(MessageReviewProperties.class)
public class MessageReviewConfig {

    public static final String EXECUTOR = "messageReviewExecutor";

    static final int THREADS = 3;
    static final int QUEUE = 60;

    @Bean(name = EXECUTOR, destroyMethod = "shutdownNow")
    public ExecutorService messageReviewExecutor() {
        AtomicInteger counter = new AtomicInteger();
        ThreadPoolExecutor pool = new ThreadPoolExecutor(THREADS, THREADS, 60L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(QUEUE), runnable -> {
                    Thread thread = new Thread(runnable, "relecteur-message-" + counter.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                }, new ThreadPoolExecutor.AbortPolicy());
        pool.allowCoreThreadTimeOut(true);
        return pool;
    }
}
