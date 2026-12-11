package fr.claudegateway.atelier.routine.bench;

import java.io.IOException;
import java.io.InputStream;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.ObjectMapper;

import fr.claudegateway.atelier.AtelierMessage;
import fr.claudegateway.atelier.AtelierMessageRepository;

/**
 * <b>Le banc des routines</b> (F-296 / SF-296-01) : rejoue le score mécanique d'une liste de manqués attendus sur
 * des réponses de routine <b>déjà rendues</b> (le 10/12 pour la mesure de départ, les routines suivantes pour la
 * mesure après chaque correctif). Lecture seule ; chaque message est relu par {@code id + user_id} (isolation).
 */
@Service
public class RoutineBenchService {

    /** Au plus autant de réponses par requête. */
    static final int MAX_MESSAGES = 20;
    /** Au plus autant de cas fournis dans la requête. */
    static final int MAX_CASES = 50;

    private static final Pattern FIXTURE_ID = Pattern.compile("[0-9A-Za-z][0-9A-Za-z._-]{0,63}");

    private final AtelierMessageRepository messages;
    private final ObjectMapper mapper = new ObjectMapper();

    public RoutineBenchService(AtelierMessageRepository messages) {
        this.messages = messages;
    }

    /** La liste attendue rangée avec l'application. */
    public record Fixture(String id, String title, String source, List<RoutineBenchCase> cases) {
    }

    /** Le score d'une réponse. */
    public record MessageScore(UUID messageId, OffsetDateTime createdAt, RoutineBenchScorer.Score score) {
    }

    /** Le rapport du banc : par réponse, puis l'union. */
    public record Report(String fixture, int total, List<MessageScore> messages, RoutineBenchScorer.Score union,
            List<String> missing) {
    }

    @Transactional(readOnly = true)
    public Report score(UUID userId, String fixtureId, List<RoutineBenchCase> inlineCases, List<UUID> messageIds) {
        List<RoutineBenchCase> cases = casesOf(fixtureId, inlineCases);
        if (messageIds == null || messageIds.isEmpty()) {
            throw new RoutineBenchException("Au moins une réponse à noter (messageIds).", false);
        }
        List<UUID> ids = List.copyOf(new LinkedHashSet<>(messageIds));
        if (ids.size() > MAX_MESSAGES) {
            throw new RoutineBenchException("Au plus " + MAX_MESSAGES + " réponses par banc.", false);
        }
        List<MessageScore> scores = new ArrayList<>();
        for (UUID id : ids) {
            if (id == null) {
                throw new RoutineBenchException("Identifiant de réponse vide.", false);
            }
            AtelierMessage message = messages.findByIdAndUserId(id, userId)
                    .orElseThrow(() -> new RoutineBenchException("Réponse introuvable : " + id, true));
            if (!"ASSISTANT".equals(message.getRole())) {
                throw new RoutineBenchException("Ce message n'est pas une réponse de l'agent : " + id, false);
            }
            scores.add(new MessageScore(id, message.getCreatedAt(),
                    RoutineBenchScorer.score(cases, message.getContent())));
        }
        RoutineBenchScorer.Score union = RoutineBenchScorer.union(cases,
                scores.stream().map(MessageScore::score).toList());
        List<String> missing = union.results().stream().filter(r -> !r.found()).map(r -> r.id()).toList();
        return new Report(fixtureId == null || fixtureId.isBlank() ? "requête" : fixtureId, cases.size(),
                List.copyOf(scores), union, missing);
    }

    /** Lit une liste attendue rangée sous {@code routine-bench/<id>.json}. */
    public Fixture fixture(String id) {
        if (id == null || !FIXTURE_ID.matcher(id).matches()) {
            throw new RoutineBenchException("Banc inconnu : " + id, true);
        }
        try (InputStream in = RoutineBenchService.class.getResourceAsStream("/routine-bench/" + id + ".json")) {
            if (in == null) {
                throw new RoutineBenchException("Banc inconnu : " + id, true);
            }
            Fixture fixture = mapper.readValue(in, Fixture.class);
            validate(fixture.cases());
            return fixture;
        } catch (IOException ex) {
            throw new IllegalStateException("Banc illisible : " + id, ex);
        }
    }

    private List<RoutineBenchCase> casesOf(String fixtureId, List<RoutineBenchCase> inlineCases) {
        if (inlineCases != null && !inlineCases.isEmpty()) {
            if (inlineCases.size() > MAX_CASES) {
                throw new RoutineBenchException("Au plus " + MAX_CASES + " cas par banc.", false);
            }
            validate(inlineCases);
            return List.copyOf(inlineCases);
        }
        if (fixtureId == null || fixtureId.isBlank()) {
            throw new RoutineBenchException("Nommer un banc (fixture) ou fournir les cas attendus (cases).", false);
        }
        return fixture(fixtureId.trim()).cases();
    }

    private static void validate(List<RoutineBenchCase> cases) {
        for (RoutineBenchCase c : cases) {
            if (c == null || c.id() == null || c.id().isBlank() || c.kind() == null || c.patterns().isEmpty()) {
                throw new RoutineBenchException("Chaque cas demande un id, un kind et au moins un repère.", false);
            }
            for (String pattern : c.patterns()) {
                String invalid = pattern == null ? "vide" : RoutineBenchScorer.invalidPattern(pattern);
                if (invalid != null) {
                    throw new RoutineBenchException("Repère invalide pour " + c.id() + " : " + invalid, false);
                }
            }
        }
    }
}
