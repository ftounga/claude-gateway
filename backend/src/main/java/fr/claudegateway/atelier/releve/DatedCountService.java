package fr.claudegateway.atelier.releve;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;

import fr.claudegateway.atelier.AtelierMessage;
import fr.claudegateway.atelier.AtelierMessageRepository;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.mcp.McpSecretFilter;
import fr.claudegateway.runner.channel.RunnerCallResult;

/**
 * <b>Les relevés datés</b> (F-314 / SF-314-01) : enregistre celui qu'une commande {@code bash} rend, le compare au
 * précédent, et contrôle les totaux d'un message prêt à partir. La passerelle compte ; le modèle ne donne jamais le
 * nombre. Ne lève jamais : une panne laisse le tour continuer.
 *
 * <p><b>Isolation</b> : toute lecture filtre {@code user_id}, puis le poste (ou le terminal sans poste).</p>
 *
 * <p><b>Coupe-circuit</b> : {@code app.atelier.releve.enabled=false} ⇒ comportement d'avant F-314.</p>
 */
@Service
public class DatedCountService {

    private static final Logger log = LoggerFactory.getLogger(DatedCountService.class);
    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    /** Le paramètre de {@code bash} qui demande un relevé. */
    public static final String PARAMETER = "releve";
    static final int MAX_SUBJECT = 200;
    static final int MAX_CRITERIA = 1_000;
    static final long KEPT_DAYS = 30;

    /** Ajout FIXE à la description de {@code bash} : le préfixe caché reste intact d'un tour à l'autre. */
    public static final String TOOL_DESCRIPTION = " TOTAUX D'UN MESSAGE : un total ou une liste complète destinés à un "
            + "message ou un mail se relèvent, ils ne se comptent pas à la main. Passe releve {objet, criteres} sur la "
            + "commande qui rend la liste complète : une ligne par élément, sans en-tête, sans total, sans erreur ; après "
            + "une tabulation, un groupe facultatif (« ouvert », « fermé ») pour les sous-totaux. La passerelle compte, "
            + "date, garde la liste et dit l'écart avec le relevé précédent. D'un relevé à l'autre, reprends le même "
            + "objet, les mêmes critères et la même commande.";

    private final DatedCountRepository counts;
    private final AtelierMessageRepository messages;
    private final McpSecretFilter secrets;
    private final Clock clock;
    private final boolean enabled;
    private final int freshMinutes;
    private final int minCount;

    public DatedCountService(DatedCountRepository counts, AtelierMessageRepository messages, McpSecretFilter secrets,
            Clock clock,
            @Value("${app.atelier.releve.enabled:true}") boolean enabled,
            @Value("${app.atelier.releve.fresh-minutes:60}") int freshMinutes,
            @Value("${app.atelier.releve.min-count:4}") int minCount) {
        this.counts = counts;
        this.messages = messages;
        this.secrets = secrets;
        this.clock = clock;
        this.enabled = enabled;
        this.freshMinutes = Math.max(5, Math.min(1440, freshMinutes));
        this.minCount = Math.max(2, Math.min(1000, minCount));
    }

    /** Le schéma du paramètre {@value #PARAMETER}. */
    public static Map<String, Object> parameterSchema() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("objet", Map.of("type", "string"));
        properties.put("criteres", Map.of("type", "string"));
        return Map.of("type", "object", "properties", properties, "required", List.of("objet", "criteres"));
    }

    /** Vrai pour un terminal relié à un poste, hors terminal Teams, coupe-circuit levé. */
    public boolean isActiveFor(Workspace workspace) {
        return enabled && workspace != null && workspace.isRunnerTarget() && !workspace.isTeamsTerminal();
    }

    /** Vrai si cet appel de {@code bash} demande un relevé. */
    public static boolean isRequested(JsonNode input) {
        return input != null && input.path(PARAMETER).isObject();
    }

    /** Range le relevé rendu par la commande ; rend la note à placer en tête du résultat. */
    public String record(UUID userId, Workspace workspace, JsonNode input, RunnerCallResult result) {
        String subject = cut(input.path(PARAMETER).path("objet").asText("").strip(), MAX_SUBJECT);
        String criteria = cut(input.path(PARAMETER).path("criteres").asText("").strip(), MAX_CRITERIA);
        String refusal = refusalOf(input, result, subject, criteria);
        CountListing.Reading reading = refusal == null ? CountListing.read(result.streamed()) : null;
        if (reading != null && reading.refused()) {
            refusal = reading.refusal();
        }
        if (refusal != null) {
            return "[Relevé REFUSÉ par la passerelle : " + refusal + ". Aucun total n'est enregistré.]\n";
        }
        try {
            // Le total est déjà calculé : le filtre ne touche que ce qui se garde et se montre.
            String command = secrets.maskString(input.path("command").asText(""));
            List<CountListing.Element> elements = reading.elements().stream()
                    .map(e -> new CountListing.Element(secrets.maskString(e.text()), e.group())).toList();
            Instant now = clock.instant();
            List<DatedCount> recent = recent(userId, workspace, now);
            DatedCount previous = recent.stream().filter(c -> CountWords.sameSubject(c.getSubject(), subject)).findFirst()
                    .orElse(null);
            CountDelta delta = CountDelta.between(previous, criteria, command, elements);
            DatedCount saved = counts.save(DatedCount.builder().userId(userId).workspaceId(workspace.getId())
                    .hostId(workspace.getHostId()).subject(subject).criteria(criteria).command(command)
                    .total(reading.elements().size()).elements(CountListing.toJson(elements))
                    .changeKind(delta.kind()).changeNote(previous == null ? null : "relevé du "
                            + CountCheck.when(previous.getTakenAt()) + " (" + previous.getTotal() + ") : " + delta.describe())
                    .takenAt(OffsetDateTime.ofInstant(now, PARIS)).build());
            log.info("Relevé enregistré : total={}, écart={} (workspace={})", saved.getTotal(), delta.kind(),
                    workspace.getId());
            return note(saved, previous, delta, reading, neighbours(recent, subject));
        } catch (RuntimeException ex) {
            log.warn("Relevé non enregistré ({}, workspace={})", ex.getClass().getSimpleName(), workspace.getId());
            return "[Relevé NON enregistré : panne de la passerelle. Ne donne pas ce total comme relevé.]\n";
        }
    }

    private static String refusalOf(JsonNode input, RunnerCallResult result, String subject, String criteria) {
        if (subject.isEmpty() || criteria.isEmpty()) {
            return "objet et critères sont requis";
        }
        if (input.path("run_in_background").asBoolean(false)) {
            return "la commande tourne en arrière-plan ; relève au premier plan";
        }
        if (!result.ok() || result.exitCode() == null || result.exitCode() != 0) {
            return "la commande n'a pas réussi, la liste peut être incomplète";
        }
        return result.truncated() || result.streamTruncated() ? "la sortie est tronquée, la liste est incomplète" : null;
    }

    private static String note(DatedCount saved, DatedCount previous, CountDelta delta, CountListing.Reading reading,
            List<DatedCount> neighbours) {
        StringBuilder text = new StringBuilder("[Relevé enregistré] ").append(CountCheck.describe(saved))
                .append(".\nTotal : ").append(saved.getTotal())
                .append(" (calculé par la passerelle ; c'est lui qu'un message reprend)\n");
        Map<String, Integer> groups = CountListing.groups(reading.elements());
        // « Total : N » : la forme que la porte des faits (F-304) reconnaît pour un compte à un chiffre.
        groups.forEach((group, total) -> text.append("Total : ").append(total).append(" — ").append(group).append('\n'));
        if (reading.duplicates() > 0) {
            text.append(reading.duplicates()).append(" ligne(s) en double, comptée(s) une fois.\n");
        }
        if (previous != null) {
            text.append("Relevé précédent : ").append(previous.getTotal()).append(", le ")
                    .append(CountCheck.when(previous.getTakenAt())).append(". Écart : ").append(delta.describe()).append(".\n");
            if (delta.commandChanged() || delta.criteriaChanged()) {
                text.append("Critères précédents : ").append(previous.getCriteria()).append("\nCommande précédente : ")
                        .append(cut(previous.getCommand(), 1_500)).append('\n');
            }
        } else if (!neighbours.isEmpty()) {
            text.append("Objets voisins déjà relevés sur ce poste (reprends le nom exact si c'est le même) : ")
                    .append(String.join(" ; ", neighbours.stream().map(CountCheck::describe).toList())).append(".\n");
        }
        return text.append('\n').toString();
    }

    private static List<DatedCount> neighbours(List<DatedCount> recent, String subject) {
        return CountCheck.known(recent).stream().filter(CountCheck.Known::latest)
                .filter(k -> k.words().stream().anyMatch(CountWords.of(subject)::contains)).limit(5)
                .map(CountCheck.Known::count).toList();
    }

    /** Le verdict des totaux d'une réponse. Sans bloc message/mail, aucune lecture. */
    public CountCheck.Verdict check(UUID userId, Workspace workspace, String reply, List<String> turnUserTexts) {
        if (!isActiveFor(workspace) || reply == null || !reply.contains("```")) {
            return CountCheck.Verdict.EMPTY;
        }
        Instant now = clock.instant();
        try {
            return CountCheck.check(reply, recent(userId, workspace, now), said(userId, workspace, turnUserTexts, now),
                    minCount, freshMinutes, now);
        } catch (RuntimeException ex) {
            log.warn("Contrôle des totaux non fait ({}, workspace={})", ex.getClass().getSimpleName(), workspace.getId());
            return CountCheck.Verdict.EMPTY;
        }
    }

    /** Les relevés récents du poste, le dernier d'abord (SF-314-02). */
    List<DatedCount> recent(UUID userId, Workspace workspace) {
        return recent(userId, workspace, clock.instant());
    }

    private List<DatedCount> recent(UUID userId, Workspace workspace, Instant now) {
        OffsetDateTime since = OffsetDateTime.ofInstant(now, PARIS).minusDays(KEPT_DAYS);
        return workspace.getHostId() == null
                ? counts.findTop200ByUserIdAndWorkspaceIdAndTakenAtAfterOrderByTakenAtDesc(userId, workspace.getId(), since)
                : counts.findTop200ByUserIdAndHostIdAndTakenAtAfterOrderByTakenAtDesc(userId, workspace.getHostId(), since);
    }

    /** Les paroles de l'utilisateur : la demande du tour, et celles de la fenêtre. */
    private List<String> said(UUID userId, Workspace workspace, List<String> turnUserTexts, Instant now) {
        List<String> texts = new ArrayList<>(turnUserTexts == null ? List.of() : turnUserTexts);
        messages.findTop200ByWorkspaceIdAndUserIdAndCreatedAtGreaterThanEqualOrderByCreatedAtDesc(workspace.getId(), userId,
                OffsetDateTime.ofInstant(now.minusSeconds(60L * freshMinutes), PARIS)).stream()
                .filter(m -> "USER".equals(m.getRole())).map(AtelierMessage::getContent).forEach(texts::add);
        return texts;
    }

    private static String cut(String text, int max) {
        return text.length() > max ? text.substring(0, max) : text;
    }
}
