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
 *
 * <p><b>F-285 / SF-285-03 (D5)</b> : la gateway peut répondre qu'une carte <b>attend sa validation</b>. Le runner
 * affiche alors la bulle Windows « Valider / Plus tard » ({@link TeamsConfirmBubble}) ; Valider appelle la gateway
 * ({@code /runner/teams-uia/collections/{id}/validate}). Plus tard : la carte attend dans le sujet.</p>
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
        TeamsConfirmBubble bubble = TeamsConfirmBubble.of(hotkey.powershell());
        hotkey.onPress(() -> {
            PressReply reply = press(http.get(), base, token.get());
            log.accept("Raccourci Teams : " + reply.message());
            if (reply.pending() && reply.collectionId() != null) {
                confirm(bubble, reply, () -> validate(http.get(), base, token.get(), reply.collectionId()), log);
            }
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

    /** La réponse de la gateway à un appui (F-285 / SF-285-03 : {@code pending} = carte à valider). */
    record PressReply(String message, boolean pending, String collectionId, String summary) {

        static PressReply of(String message) {
            return new PressReply(message, false, null, null);
        }
    }

    static PressReply press(HttpClient client, String base, String token) {
        if (client == null || token == null || token.isBlank()) {
            return PressReply.of("ce poste n'a pas de jeton : rien n'est envoyé.");
        }
        try {
            HttpResponse<String> response = client.send(HttpRequest.newBuilder(
                            URI.create(base + "/runner/teams-uia/hotkey")).timeout(Duration.ofSeconds(90))
                    .header("Accept", "application/json").header("X-Runner-Token", token)
                    .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                return PressReply.of("la gateway a refusé l'envoi (HTTP " + response.statusCode() + ").");
            }
            return replyOf(response.body());
        } catch (IOException e) {
            return PressReply.of("gateway injoignable (" + e.getMessage() + ").");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return PressReply.of("interrompu.");
        }
    }

    /** Lit la réponse d'un appui ; une gateway ancienne (sans {@code pending}) rend un simple message. */
    static PressReply replyOf(String body) throws IOException {
        JsonNode node = MAPPER.readTree(body == null ? "{}" : body);
        String message = node.path("message").asText("envoyé.");
        boolean pending = node.path("pending").asBoolean(false);
        String id = node.path("collectionId").isTextual() ? node.path("collectionId").asText() : null;
        String summary = node.path("summary").isTextual() ? node.path("summary").asText() : message;
        return new PressReply(message, pending && id != null && !id.isBlank(), id, summary);
    }

    /**
     * F-285 / SF-285-03 — la bulle « à valider » ; Valider appelle {@code validation}. Plus tard, une bulle en échec
     * ou un poste sans PowerShell : la carte attend dans le sujet (rien n'est perdu ni envoyé seul).
     */
    static void confirm(TeamsConfirmBubble bubble, PressReply reply, Supplier<String> validation,
            Consumer<String> log) {
        TeamsConfirmBubble.Answer answer = bubble.ask(reply.summary());
        if (answer == TeamsConfirmBubble.Answer.VALIDATE) {
            log.accept("Raccourci Teams : " + validation.get());
        } else if (answer == TeamsConfirmBubble.Answer.FAILED) {
            log.accept("Raccourci Teams : bulle impossible sur ce poste — la carte attend dans le sujet.");
        } else {
            log.accept("Raccourci Teams : plus tard — la carte attend dans le sujet.");
        }
    }

    /** « Valider » dans la bulle : la gateway envoie (tour ou précision), carte rattachée au message. */
    static String validate(HttpClient client, String base, String token, String collectionId) {
        if (client == null || token == null || token.isBlank()) {
            return "ce poste n'a pas de jeton : rien n'est envoyé.";
        }
        try {
            HttpResponse<String> response = client.send(HttpRequest.newBuilder(
                            URI.create(base + "/runner/teams-uia/collections/"
                                    + java.net.URLEncoder.encode(collectionId, java.nio.charset.StandardCharsets.UTF_8)
                                    + "/validate")).timeout(Duration.ofSeconds(90))
                    .header("Accept", "application/json").header("X-Runner-Token", token)
                    .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
            String message = MAPPER.readTree(response.body() == null || response.body().isBlank() ? "{}"
                    : response.body()).path("message").asText("");
            if (response.statusCode() != 200) {
                return message.isBlank() ? "la gateway a refusé la validation (HTTP " + response.statusCode() + ")."
                        : message;
            }
            return message.isBlank() ? "envoyé." : message;
        } catch (IOException e) {
            return "gateway injoignable (" + e.getMessage() + ").";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "interrompu.";
        }
    }
}
