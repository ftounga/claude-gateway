package fr.claudegateway.runner.teamsuia;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Le lien du raccourci Teams avec la gateway (F-283 / SF-283-04), jeton du poste : lire le réglage au démarrage
 * (puis toutes les 10 minutes, pour rattraper un réglage changé pendant une coupure), et signaler chaque appui.
 * La gateway pousse aussi le réglage dès qu'il change ({@code uia_teams_hotkey}). Démarré une seule fois par
 * runner, quel que soit le transport.
 */
public final class TeamsHotkeyLink {

    static final long REFRESH_MS = 600_000L;
    private static final AtomicBoolean STARTED = new AtomicBoolean();
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private TeamsHotkeyLink() {
    }

    /**
     * Démarre le lien (une fois par runner). Sans PowerShell Windows, rien n'est démarré.
     *
     * @param baseUrl adresse de la gateway (avec {@code /api})
     * @param token   jeton du poste, lu à chaque appel
     */
    public static void start(TeamsHotkey hotkey, boolean available, Supplier<HttpClient> http, String baseUrl,
            Supplier<String> token, Consumer<String> log) {
        if (!available || hotkey == null || !STARTED.compareAndSet(false, true)) {
            return;
        }
        String base = baseUrl == null ? "" : baseUrl.strip().replaceAll("/+$", "");
        hotkey.onPress(() -> {
            String message = press(http.get(), base, token.get());
            log.accept("Raccourci Teams : " + message);
        });
        Thread refresher = new Thread(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    JsonNode config = fetch(http.get(), base, token.get());
                    if (config != null) {
                        String error = hotkey.apply(config.path("enabled").asBoolean(false),
                                config.path("combo").asText(HotkeyCombo.DEFAULT));
                        if (error != null) {
                            log.accept("Raccourci Teams : " + error);
                        }
                    }
                } catch (RuntimeException e) {
                    // réglage illisible : on garde l'état courant, on réessaie plus tard
                }
                try {
                    Thread.sleep(REFRESH_MS);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "teams-hotkey-config");
        refresher.setDaemon(true);
        refresher.start();
    }

    static JsonNode fetch(HttpClient client, String base, String token) {
        if (client == null || token == null || token.isBlank()) {
            return null;
        }
        try {
            HttpResponse<String> response = client.send(HttpRequest.newBuilder(
                            URI.create(base + "/runner/teams-uia/hotkey")).timeout(Duration.ofSeconds(20))
                    .header("Accept", "application/json").header("X-Runner-Token", token).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            return response.statusCode() == 200 ? MAPPER.readTree(response.body()) : null;
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }

    static String press(HttpClient client, String base, String token) {
        if (client == null || token == null || token.isBlank()) {
            return "ce poste n'a pas de jeton : rien n'est envoyé.";
        }
        try {
            HttpResponse<String> response = client.send(HttpRequest.newBuilder(
                            URI.create(base + "/runner/teams-uia/hotkey")).timeout(Duration.ofSeconds(90))
                    .header("Accept", "application/json").header("X-Runner-Token", token)
                    .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                return "la gateway a refusé l'envoi (HTTP " + response.statusCode() + ").";
            }
            return MAPPER.readTree(response.body()).path("message").asText("envoyé.");
        } catch (IOException e) {
            return "gateway injoignable (" + e.getMessage() + ").";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "interrompu.";
        }
    }
}
