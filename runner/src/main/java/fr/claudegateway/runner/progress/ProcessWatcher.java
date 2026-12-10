package fr.claudegateway.runner.progress;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

import com.fasterxml.jackson.databind.ObjectMapper;

import fr.claudegateway.runner.RunnerHeaders;
import fr.claudegateway.runner.RunnerHttp;

/**
 * <b>Le suivi des process de fond</b> (F-293 / SF-293-02) : toutes les 5 s, l'instantané des process suivis — fichiers
 * {@code CG_PROGRESS} et commandes {@code run_in_background} — est poussé à la gateway
 * ({@code POST /runner/processes}) <b>s'il a changé</b>, ou toutes les 60 s comme battement tant qu'un process est
 * montré. Rien à suivre : un seul instantané vide, puis le silence.
 *
 * <p>Indépendant du transport (WebSocket ou repli) ; ne lève jamais ; ne bloque jamais un tour.</p>
 */
public final class ProcessWatcher {

    /** Capacité annoncée : ce poste suit ses process de fond et en pousse l'avancement. */
    public static final String CAPABILITY = "process_progress";

    static final Duration EVERY = Duration.ofSeconds(5);
    static final Duration KEEPALIVE = Duration.ofSeconds(60);
    /** Une gateway qui ne connaît pas la route (ancienne) : on réessaie bien plus tard. */
    static final Duration BACKOFF_UNKNOWN_ROUTE = Duration.ofMinutes(10);
    static final Duration CLEAN_EVERY = Duration.ofHours(1);
    static final int MAX_ENTRIES = 30;

    /** L'envoi d'un instantané (interface : s'éprouve sans réseau). */
    @FunctionalInterface
    public interface Uploader {
        /** @return le statut HTTP */
        int upload(String json) throws IOException;
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final ProgressFiles files;
    private final Supplier<List<TrackedProcess>> background;
    private final Uploader uploader;
    private final Supplier<Instant> clock;
    private final Consumer<String> say;

    private String lastSent;
    private Instant lastSentAt = Instant.EPOCH;
    private Instant pausedUntil = Instant.EPOCH;
    private Instant lastClean = Instant.EPOCH;
    private boolean warned;

    public ProcessWatcher(ProgressFiles files, Supplier<List<TrackedProcess>> background, Uploader uploader,
            Supplier<Instant> clock, Consumer<String> say) {
        this.files = files;
        this.background = background == null ? List::of : background;
        this.uploader = uploader;
        this.clock = clock == null ? Instant::now : clock;
        this.say = say == null ? s -> { } : say;
    }

    /** Le montage réel : fichiers du poste, commandes de fond de ce runner, client HTTP du runner. */
    public static ProcessWatcher forRuntime(String url, Supplier<String> token, Consumer<String> say) {
        return new ProcessWatcher(ProgressFiles.forRuntime(),
                fr.claudegateway.runner.BackgroundShells::trackedAll, http(RunnerHttp.client(), url, token),
                Instant::now, say);
    }

    /** L'envoi HTTP : JSON, jeton du poste en en-tête (jamais en query). */
    public static Uploader http(HttpClient client, String url, Supplier<String> token) {
        return json -> {
            String t = token == null ? null : token.get();
            if (t == null || t.isBlank()) {
                return 401;
            }
            try {
                HttpResponse<Void> r = client.send(HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofSeconds(20)).header(RunnerHeaders.TOKEN, t)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(json)).build(),
                        HttpResponse.BodyHandlers.discarding());
                return r.statusCode();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrompu", e);
            }
        };
    }

    /** Démarre le relevé sur un fil de priorité minimale. */
    public void start() {
        ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "runner-process-watch");
            thread.setDaemon(true);
            thread.setPriority(Thread.MIN_PRIORITY);
            return thread;
        });
        executor.scheduleWithFixedDelay(() -> {
            try {
                tick();
            } catch (RuntimeException e) {
                // Jamais fatal : le relevé suivant reprendra.
            }
        }, EVERY.toSeconds(), EVERY.toSeconds(), TimeUnit.SECONDS);
    }

    /** Ce qui est montré maintenant : en cours d'abord, puis les plus récents ; 30 au plus. */
    public List<TrackedProcess> snapshot() {
        List<TrackedProcess> all = new ArrayList<>(files.scan());
        try {
            all.addAll(background.get());
        } catch (RuntimeException e) {
            // Registre indisponible : les fichiers suffisent.
        }
        all.sort(Comparator.comparing((TrackedProcess p) -> !p.running())
                .thenComparing(TrackedProcess::lastSignalAt, Comparator.nullsLast(Comparator.reverseOrder())));
        return all.size() <= MAX_ENTRIES ? all : all.subList(0, MAX_ENTRIES);
    }

    /**
     * Un relevé : pousse l'instantané s'il a changé, ou s'il faut battre.
     *
     * @return vrai si un instantané est parti
     */
    public boolean tick() {
        Instant now = clock.get();
        if (Duration.between(lastClean, now).compareTo(CLEAN_EVERY) >= 0) {
            lastClean = now;
            files.clean();
        }
        if (now.isBefore(pausedUntil)) {
            return false;
        }
        List<TrackedProcess> processes = snapshot();
        String json;
        try {
            json = MAPPER.writeValueAsString(Map.of("processes", processes.stream().map(TrackedProcess::toJson)
                    .toList()));
        } catch (IOException e) {
            return false;
        }
        boolean changed = !json.equals(lastSent);
        boolean beat = !processes.isEmpty() && Duration.between(lastSentAt, now).compareTo(KEEPALIVE) >= 0;
        if (!changed && !beat) {
            return false;
        }
        int status;
        try {
            status = uploader.upload(json);
        } catch (IOException | RuntimeException e) {
            return false;
        }
        if (status == 404 || status == 405) {
            // Gateway antérieure à F-293 : elle ne connaît pas la route. On ne martèle pas.
            pausedUntil = now.plus(BACKOFF_UNKNOWN_ROUTE);
            if (!warned) {
                warned = true;
                say.accept("Process  : la passerelle ne suit pas encore les process de fond (réessai dans 10 min).");
            }
            return false;
        }
        if (status / 100 != 2) {
            return false;
        }
        lastSent = json;
        lastSentAt = now;
        return true;
    }
}
