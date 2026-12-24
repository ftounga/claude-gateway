package fr.claudegateway.teams.meeting.stt;

import java.util.List;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * <b>Implémentation HTTP compatible Whisper / OpenAI</b> du {@link TranscriptionProvider}
 * (F-128 / SF-128-04, branchée sur OpenAI en SF-128-18).
 *
 * <p>Relais Provider-First : {@code POST {base-url}/audio/transcriptions} en {@code multipart/form-data}
 * (champ {@code file} + {@code model} + {@code response_format}), exactement la forme de l'API OpenAI
 * ({@code https://api.openai.com/v1}) : auth {@code Authorization: Bearer <clé>}, réponse
 * {@code {text, language, segments?}}. Le {@code response_format} s'adapte au modèle
 * (voir {@link #responseFormat(String)}). <b>Base URL et clé configurables, rien en dur</b>
 * ({@link TranscriptionProperties}).</p>
 *
 * <p><b>Éteint par défaut.</b> Si {@link TranscriptionProperties#isConfigured()} est faux, on lève
 * {@link TranscriptionProviderUnavailableException} <b>sans aucun appel réseau</b> — l'audio ne part pas.</p>
 */
@Component
public class HttpTranscriptionProvider implements TranscriptionProvider {

    private static final Logger log = LoggerFactory.getLogger(HttpTranscriptionProvider.class);

    private final TranscriptionProperties properties;
    private final RestClient restClient;

    public HttpTranscriptionProvider(TranscriptionProperties properties, RestClient.Builder builder) {
        this.properties = properties;
        this.restClient = builder.requestFactory(requestFactory(properties)).build();
    }

    private static ClientHttpRequestFactory requestFactory(TranscriptionProperties properties) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        int millis = (int) Math.min(Integer.MAX_VALUE, properties.timeout().toMillis());
        factory.setConnectTimeout(millis);
        factory.setReadTimeout(millis);
        return factory;
    }

    @Override
    public Transcript transcribe(byte[] audio, String contentType, String languageHint) {
        WhisperResponse response = call(audio, contentType, languageHint, properties.model());
        return new Transcript(render(response), response.language());
    }

    /**
     * <b>Répliques horodatées</b> (F-309 / SF-309-01). Seuls les modèles Whisper rendent des segments : un autre
     * modèle configuré (dictée) laisse ici la place à {@value #WORDS_MODEL}.
     */
    @Override
    public SegmentTranscript transcribeSegments(byte[] audio, String contentType, String languageHint) {
        String model = "verbose_json".equals(responseFormat(properties.model())) ? properties.model() : WORDS_MODEL;
        WhisperResponse response = call(audio, contentType, languageHint, model);
        List<TimedSegment> segments = new java.util.ArrayList<>();
        if (response.segments() != null) {
            for (WhisperSegment segment : response.segments()) {
                String text = segment.text() == null ? "" : segment.text().strip();
                if (!text.isEmpty()) {
                    double start = segment.start() == null ? 0d : Math.max(0d, segment.start());
                    double end = segment.end() == null ? start : Math.max(start, segment.end());
                    segments.add(new TimedSegment(start, end, text));
                }
            }
        }
        if (segments.isEmpty() && response.text() != null && !response.text().isBlank()) {
            // Du texte sans instants : rendu au début de l'extrait plutôt que perdu.
            segments.add(new TimedSegment(0d, 0d, response.text().strip()));
        }
        return new SegmentTranscript(segments, response.language());
    }

    /** L'appel commun à {@link #transcribe} et {@link #transcribeSegments}. */
    private WhisperResponse call(byte[] audio, String contentType, String languageHint, String model) {
        if (!properties.isConfigured()) {
            throw new TranscriptionProviderUnavailableException(
                    "STT non configuré : aucun service de transcription n'est paramétré.");
        }
        if (audio == null || audio.length == 0) {
            throw new TranscriptionProviderException("Audio vide : rien à transcrire.");
        }
        if (audio.length > properties.maxAudioBytes()) {
            throw new TranscriptionProviderException("Audio trop volumineux pour le service STT ("
                    + audio.length + " octets, max " + properties.maxAudioBytes() + ").");
        }

        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        body.add("file", new NamedAudio(audio, filename(contentType)));
        body.add("model", model);
        body.add("response_format", responseFormat(model));
        String language = languageHint != null && !languageHint.isBlank()
                ? languageHint : properties.language();
        if (language != null && !language.isBlank()) {
            body.add("language", language);
        }

        try {
            WhisperResponse response = restClient.post()
                    .uri(properties.baseUrl().stripTrailing().replaceAll("/+$", "") + "/audio/transcriptions")
                    .header("Authorization", "Bearer " + properties.apiKey())
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(body)
                    .retrieve()
                    .onStatus(HttpStatusCode::isError, (request, resp) -> {
                        throw new TranscriptionProviderException(
                                "Le service STT a répondu une erreur (" + resp.getStatusCode().value() + ").");
                    })
                    .body(WhisperResponse.class);
            if (response == null) {
                throw new TranscriptionProviderException("Réponse vide du service STT.");
            }
            return response;
        } catch (TranscriptionProviderException e) {
            throw e;
        } catch (RestClientException e) {
            log.warn("Appel au service STT en échec (modèle={})", model);
            throw new TranscriptionProviderException("Échec de l'appel au service de transcription.", e);
        }
    }

    /** Seuls les modèles Whisper rendent l'horodatage par mot (F-215 / SF-215-01). */
    static final String WORDS_MODEL = "whisper-1";

    /**
     * <b>Mode mots</b> (F-215 / SF-215-01) : {@code verbose_json} + {@code timestamp_granularities[]=word}.
     * Le modèle est forcé sur {@value #WORDS_MODEL} — {@code gpt-4o-transcribe} ne rend pas de mots
     * horodatés ; le modèle configuré (dictée, réunions) n'est pas touché.
     */
    @Override
    public WordTranscript transcribeWords(byte[] audio, String contentType, String languageHint) {
        if (!properties.isConfigured()) {
            throw new TranscriptionProviderUnavailableException(
                    "STT non configuré : aucun service de transcription n'est paramétré.");
        }
        if (audio == null || audio.length == 0) {
            throw new TranscriptionProviderException("Audio vide : rien à transcrire.");
        }
        if (audio.length > properties.maxAudioBytes()) {
            throw new TranscriptionProviderException("Audio trop volumineux pour le service STT ("
                    + audio.length + " octets, max " + properties.maxAudioBytes() + ").");
        }
        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
        body.add("file", new NamedAudio(audio, filename(contentType)));
        body.add("model", WORDS_MODEL);
        body.add("response_format", "verbose_json");
        body.add("timestamp_granularities[]", "word");
        String language = languageHint != null && !languageHint.isBlank()
                ? languageHint : properties.language();
        if (language != null && !language.isBlank()) {
            body.add("language", language);
        }
        try {
            WordsResponse response = restClient.post()
                    .uri(properties.baseUrl().stripTrailing().replaceAll("/+$", "") + "/audio/transcriptions")
                    .header("Authorization", "Bearer " + properties.apiKey())
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(body)
                    .retrieve()
                    .onStatus(HttpStatusCode::isError, (request, resp) -> {
                        throw new TranscriptionProviderException(
                                "Le service STT a répondu une erreur (" + resp.getStatusCode().value() + ").");
                    })
                    .body(WordsResponse.class);
            if (response == null) {
                throw new TranscriptionProviderException("Réponse vide du service STT.");
            }
            return toWords(response);
        } catch (TranscriptionProviderException e) {
            throw e;
        } catch (RestClientException e) {
            log.warn("Appel au service STT (mots) en échec (modèle={})", WORDS_MODEL);
            throw new TranscriptionProviderException("Échec de l'appel au service de transcription.", e);
        }
    }

    /** Les mots relus, dans l'ordre ; un mot vide est écarté, un instant manquant ou inversé est borné. */
    static WordTranscript toWords(WordsResponse response) {
        List<TimedWord> words = new java.util.ArrayList<>();
        if (response.words() != null) {
            for (WhisperWord w : response.words()) {
                String text = w.word() == null ? "" : w.word().strip();
                if (text.isEmpty()) {
                    continue;
                }
                double start = w.start() == null ? 0d : Math.max(0d, w.start());
                double end = w.end() == null ? start : Math.max(start, w.end());
                words.add(new TimedWord(text, start, end));
            }
        }
        double duration = response.duration() != null ? response.duration()
                : words.isEmpty() ? 0d : words.get(words.size() - 1).end();
        return new WordTranscript(words, duration, response.language());
    }

    /**
     * Le {@code response_format} adapté au modèle OpenAI. Seuls les modèles <b>Whisper</b> acceptent
     * {@code verbose_json} (segments horodatés) ; {@code gpt-4o-transcribe} / {@code gpt-4o-mini-transcribe}
     * n'acceptent que {@code json} ou {@code text} (un {@code verbose_json} y renvoie un 400). On demande
     * donc {@code verbose_json} pour Whisper (transcript horodaté) et {@code json} sinon (texte brut, le
     * rendu retombe alors sur le texte complet).
     */
    private static String responseFormat(String model) {
        String name = model == null ? "" : model.toLowerCase(Locale.ROOT);
        return name.startsWith("whisper") ? "verbose_json" : "json";
    }

    /** Construit un texte horodaté depuis les segments ({@code [mm:ss] texte}), sinon le texte brut. */
    private static String render(WhisperResponse response) {
        List<WhisperSegment> segments = response.segments();
        if (segments == null || segments.isEmpty()) {
            return response.text() == null ? "" : response.text().strip();
        }
        StringBuilder out = new StringBuilder();
        for (WhisperSegment segment : segments) {
            String text = segment.text() == null ? "" : segment.text().strip();
            if (text.isEmpty()) {
                continue;
            }
            out.append('[').append(timestamp(segment.start())).append("] ").append(text).append('\n');
        }
        return out.length() == 0 && response.text() != null ? response.text().strip() : out.toString().strip();
    }

    private static String timestamp(Double seconds) {
        long total = seconds == null ? 0 : Math.max(0, Math.round(seconds));
        return String.format(Locale.ROOT, "%02d:%02d", total / 60, total % 60);
    }

    private static String filename(String contentType) {
        String type = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        if (type.contains("ogg")) {
            return "audio.ogg";
        }
        if (type.contains("mp4") || type.contains("m4a")) {
            return "audio.m4a";
        }
        if (type.contains("mpeg") || type.contains("mp3")) {
            return "audio.mp3";
        }
        if (type.contains("flac")) {
            return "audio.flac";
        }
        if (type.contains("wav")) {
            return "audio.wav";
        }
        return "audio.webm";
    }

    /** Une partie fichier nommée : le service a besoin d'un nom de fichier pour deviner le format. */
    private static final class NamedAudio extends ByteArrayResource {
        private final String filename;

        private NamedAudio(byte[] content, String filename) {
            super(content);
            this.filename = filename;
        }

        @Override
        public String getFilename() {
            return filename;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record WhisperResponse(String text, String language, List<WhisperSegment> segments) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record WordsResponse(String text, String language, Double duration, List<WhisperWord> words) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record WhisperWord(String word, Double start, Double end) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record WhisperSegment(Double start, Double end, String text) {
    }
}
