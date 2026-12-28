package fr.claudegateway.atelier.releve;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import fr.claudegateway.atelier.releve.CountClaims.Claim;
import fr.claudegateway.atelier.sends.MessageBlocks;

/**
 * <b>Les totaux d'un message face aux relevés datés</b> (F-314 / SF-314-01). Chaque compte d'un bloc
 * {@code ```message} / {@code ```mail} est celui du dernier relevé de l'objet, ou il est signalé. Aucune IA ne juge. Pur.
 */
public final class CountCheck {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd/MM/yyyy 'à' HH:mm");
    private static final Pattern EXTRACT = Pattern.compile(
            "(?iu)\\b(?:dont|par exemple|notamment|entre autres|extrait|such as|including|e\\.g\\.|for example)\\b");
    private static final int MAX_BLOCKS = 8;
    private static final int MAX_CLAIMS = 20;

    /** Le verdict d'un compte. */
    public enum Status {
        /** C'est le total (ou un groupe) d'un relevé, frais ou daté dans le message. */
        BACKED,
        /** Dit par l'utilisateur dans la fenêtre. */
        SAID,
        /** Le bon total, mais d'un relevé ancien que le message ne date pas. */
        STALE,
        /** Un relevé du même objet donne un autre total. */
        CONTRADICTED,
        /** Aucun relevé ne porte ce compte. */
        MISSING,
        /** La liste du message oublie des éléments du relevé. */
        INCOMPLETE;

        boolean issue() {
            return this != BACKED && this != SAID;
        }
    }

    /**
     * @param text    le compte tel qu'écrit
     * @param count   le relevé qui l'adosse ou le contredit, {@code null} sans relevé
     * @param group   le groupe du relevé qui l'adosse, {@code null} pour le total
     * @param missing les éléments oubliés ({@link Status#INCOMPLETE})
     */
    public record Finding(String text, Status status, DatedCount count, String group, List<String> missing) {
    }

    public record BlockFindings(int index, String title, List<Finding> findings) {
    }

    public record Verdict(List<BlockFindings> blocks) {

        public static final Verdict EMPTY = new Verdict(List.of());

        public boolean hasIssues() {
            return blocks.stream().flatMap(b -> b.findings().stream()).anyMatch(f -> f.status().issue());
        }

        public long issueCount() {
            return blocks.stream().flatMap(b -> b.findings().stream()).filter(f -> f.status().issue()).count();
        }

        public long findingCount() {
            return blocks.stream().mapToLong(b -> b.findings().size()).sum();
        }
    }

    /** Un relevé prêt à comparer. {@code latest} : aucun relevé plus récent ne porte sur le même objet. */
    record Known(DatedCount count, boolean latest, Set<String> words, List<CountListing.Element> elements,
            Map<String, Integer> groups) {
    }

    private CountCheck() {
    }

    /** @param counts les relevés, le plus récent d'abord */
    static List<Known> known(List<DatedCount> counts) {
        List<Known> known = new ArrayList<>();
        for (DatedCount count : counts) {
            boolean latest = known.stream().noneMatch(k -> CountWords.sameSubject(k.count().getSubject(),
                    count.getSubject()));
            List<CountListing.Element> elements = CountListing.fromJson(count.getElements());
            known.add(new Known(count, latest, CountWords.of(count.getSubject()), elements,
                    CountListing.groups(elements)));
        }
        return known;
    }

    static Verdict check(String reply, List<DatedCount> counts, List<String> userTexts, int minCount, long freshMinutes,
            Instant now) {
        List<MessageBlocks.Block> blocks = MessageBlocks.parse(reply);
        if (blocks.isEmpty()) {
            return Verdict.EMPTY;
        }
        List<Known> known = known(counts);
        Set<String> said = new HashSet<>();
        for (String text : userTexts) {
            CountClaims.of(text).forEach(c -> said.add(c.value() + " " + c.noun()));
        }
        List<BlockFindings> out = new ArrayList<>();
        for (MessageBlocks.Block block : blocks.subList(0, Math.min(MAX_BLOCKS, blocks.size()))) {
            String text = (block.subject() == null ? "" : block.subject() + "\n") + (block.body() == null ? "" : block.body());
            List<Finding> findings = findingsOf(text, known, said, minCount, now.minusSeconds(60 * freshMinutes));
            if (!findings.isEmpty()) {
                out.add(new BlockFindings(block.index(), title(block), findings));
            }
        }
        return new Verdict(List.copyOf(out));
    }

    private static List<Finding> findingsOf(String text, List<Known> known, Set<String> said, int minCount, Instant fresh) {
        List<Finding> findings = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        List<Claim> claims = CountClaims.of(text);
        for (Claim claim : claims.subList(0, Math.min(MAX_CLAIMS, claims.size()))) {
            Finding finding = judge(claim, claims, text, known, said, minCount, fresh);
            if (finding != null && seen.add(finding.text() + finding.status())) {
                findings.add(finding);
            }
        }
        for (Finding cited : List.copyOf(findings)) {
            Finding incomplete = cited.status() == Status.BACKED ? incompleteList(cited, text) : null;
            if (incomplete != null && seen.add(cited.count().getId() + "/" + cited.group())) {
                findings.add(incomplete);
            }
        }
        return List.copyOf(findings);
    }

    private static Finding judge(Claim claim, List<Claim> claims, String text, List<Known> known, Set<String> said,
            int minCount, Instant fresh) {
        Known stale = null;
        for (Known k : known) {
            String group = matching(claim, k);
            if (group == null) {
                continue;
            }
            boolean dated = cites(k.latest() ? text : claim.line(), k.count().getTakenAt());
            if (dated || k.latest() && !k.count().getTakenAt().toInstant().isBefore(fresh)) {
                return new Finding(claim.text(), Status.BACKED, k.count(), group.isEmpty() ? null : group, List.of());
            }
            if (k.latest() && stale == null) {
                stale = k;
            }
        }
        if (said.contains(claim.value() + " " + claim.noun())) {
            return new Finding(claim.text(), Status.SAID, null, null, List.of());
        }
        if (stale != null) {
            return new Finding(claim.text(), Status.STALE, stale.count(), null, List.of());
        }
        boolean counted = claim.value() >= minCount;
        for (Known k : known) {
            if (k.latest() && k.words().contains(claim.noun()) && !claim.subset() && !totalOnSameLine(claim, claims, k)
                    && CountWords.coverage(k.words(), claim.context()) >= (counted ? 0.5 : 0.75)
                    && (counted || k.words().size() > 1)) {
                return new Finding(claim.text(), Status.CONTRADICTED, k.count(), null, List.of());
            }
        }
        return counted ? new Finding(claim.text(), Status.MISSING, null, null, List.of()) : null;
    }

    /** Le total ({@code ""}) ou le groupe du relevé que le compte reprend ; {@code null} sinon. */
    static String matching(Claim claim, Known k) {
        if (claim.value() == k.count().getTotal()
                && (k.words().contains(claim.noun()) || k.words().stream().anyMatch(claim.context()::contains))) {
            return "";
        }
        for (Map.Entry<String, Integer> group : k.groups().entrySet()) {
            Set<String> words = CountWords.of(group.getKey());
            if (group.getValue() == claim.value() && (words.contains(claim.noun())
                    || k.words().contains(claim.noun()) && words.stream().anyMatch(claim.context()::contains))) {
                return group.getKey();
            }
        }
        return null;
    }

    /** « 6 des 40 LB » : le total est bien là, l'autre nombre en est une partie, pas un démenti. */
    private static boolean totalOnSameLine(Claim claim, List<Claim> claims, Known k) {
        return claims.stream().anyMatch(c -> c != claim && c.line().equals(claim.line()) && matching(c, k) != null);
    }

    private static boolean cites(String text, OffsetDateTime takenAt) {
        LocalDate day = takenAt.atZoneSameInstant(PARIS).toLocalDate();
        return Pattern.compile("(?<!\\d)0?" + day.getDayOfMonth() + "[/.]0?" + day.getMonthValue() + "(?!\\d)|"
                + day).matcher(text).find();
    }

    private static Finding incompleteList(Finding cited, String text) {
        if (EXTRACT.matcher(text).find()) {
            return null;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        List<String> elements = CountListing.fromJson(cited.count().getElements()).stream()
                .filter(e -> cited.group() == null || cited.group().equals(e.group())).map(CountListing.Element::text).toList();
        List<String> missing = elements.stream().filter(e -> !named(lower, e.toLowerCase(Locale.ROOT))).toList();
        int listed = elements.size() - missing.size();
        return listed >= 3 && !missing.isEmpty() && listed * 2 >= elements.size()
                ? new Finding(cited.text(), Status.INCOMPLETE, cited.count(), cited.group(), missing) : null;
    }

    /** Vrai si l'élément est écrit en entier : « a.fr » n'est pas nommé par « aa.fr ». */
    private static boolean named(String text, String element) {
        for (int at = text.indexOf(element); at >= 0; at = text.indexOf(element, at + 1)) {
            int end = at + element.length();
            if ((at == 0 || !Character.isLetterOrDigit(text.charAt(at - 1)))
                    && (end == text.length() || !Character.isLetterOrDigit(text.charAt(end)))) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ textes

    static String when(OffsetDateTime at) {
        return at.atZoneSameInstant(PARIS).format(WHEN);
    }

    /** « 9 sites de prod, relevé le 21/12/2026 à 15:15 » */
    static String describe(DatedCount count) {
        return "« " + count.getSubject() + " » : " + count.getTotal() + ", relevé le " + when(count.getTakenAt());
    }

    static String describe(Finding f) {
        return "« " + f.text() + " » — " + switch (f.status()) {
            case STALE -> "relevé ancien, à refaire ou à dater dans le message (" + describe(f.count()) + ")";
            case CONTRADICTED -> "le dernier relevé donne un autre total (" + describe(f.count()) + ")";
            case INCOMPLETE -> "la liste oublie " + f.missing().size() + " élément(s) du relevé : "
                    + CountDelta.named(f.missing());
            case MISSING -> "aucun relevé ne porte ce total";
            default -> "adossé";
        };
    }

    /** La consigne de la relance (message du tour, jamais dans la consigne système). */
    public static String relaunchMessage(Verdict verdict) {
        return "[Contrôle des totaux de la gateway] Un message prêt à partir porte des totaux qui ne viennent pas du "
                + "dernier relevé daté :\n" + issues(verdict)
                + "Refais chaque comptage par bash avec releve {objet, criteres} : une ligne par élément, la passerelle "
                + "compte. Reprends dans le message le total rendu, avec les mots de l'objet. Un sous-total passe par un "
                + "groupe (deuxième colonne). Si tu ne peux pas relever, retire le nombre. Rends ensuite la réponse "
                + "complète (pas un complément).\n";
    }

    /** Le bandeau joint à la réponse quand l'écart persiste. */
    public static String banner(Verdict verdict) {
        return !verdict.hasIssues() ? "" : "\n\n---\n**Total sans relevé** : ces nombres ne viennent pas du dernier relevé "
                + "daté. Vérifiez avant d'envoyer :\n" + issues(verdict);
    }

    private static String issues(Verdict verdict) {
        StringBuilder text = new StringBuilder();
        for (BlockFindings block : verdict.blocks()) {
            for (Finding f : block.findings()) {
                if (f.status().issue()) {
                    text.append("- ").append(block.title()).append(" : ").append(describe(f)).append('\n');
                }
            }
        }
        return text.toString();
    }

    /** Une ligne de journal : des nombres, jamais de contenu. */
    public static String logLine(Verdict verdict, boolean relaunched) {
        return "Contrôle des totaux : " + verdict.findingCount() + " compte(s), " + verdict.issueCount()
                + " à revoir, relance=" + (relaunched ? "oui" : "non");
    }

    private static String title(MessageBlocks.Block block) {
        String nature = block.kind() == fr.claudegateway.atelier.sends.MessageBlockSend.Kind.MAIL ? "mail" : "message";
        return nature + " n° " + (block.index() + 1) + (block.recipient() == null ? "" : " à " + block.recipient());
    }

    // ------------------------------------------------------------------ relevé du tour

    /** Ajoute les comptes au contrôle des faits de la réponse ({@code factCheck}, F-304), bloc par bloc. */
    public static JsonNode mergeInto(JsonNode factCheck, Verdict verdict) {
        if (verdict == null || verdict.blocks().isEmpty()) {
            return factCheck;
        }
        ObjectNode check = factCheck instanceof ObjectNode object ? object : MAPPER.createObjectNode();
        ArrayNode blocks = check.withArray("blocks");
        for (BlockFindings block : verdict.blocks()) {
            ObjectNode target = null;
            for (JsonNode node : blocks) {
                if (node.path("index").asInt(-1) == block.index()) {
                    target = (ObjectNode) node;
                }
            }
            if (target == null) {
                target = blocks.addObject().put("index", block.index()).put("title", block.title());
            }
            ArrayNode counts = target.putArray("counts");
            block.findings().forEach(f -> counts.add(toJson(f)));
        }
        return check;
    }

    /** Comme {@link #mergeInto}, dans le relevé du tour déjà sérialisé ; inchangé s'il est illisible. */
    public static String attachTo(String reportJson, Verdict verdict) {
        if (verdict == null || verdict.blocks().isEmpty()) {
            return reportJson;
        }
        try {
            JsonNode parsed = reportJson == null || reportJson.isBlank() ? MAPPER.createObjectNode()
                    : MAPPER.readTree(reportJson);
            if (!(parsed instanceof ObjectNode report)) {
                return reportJson;
            }
            String field = fr.claudegateway.atelier.factcheck.MessageFacts.REPORT_FIELD;
            report.set(field, mergeInto(report.get(field), verdict));
            return MAPPER.writeValueAsString(report);
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            return reportJson;
        }
    }

    private static final int SHOWN_ELEMENTS = 200;

    private static ObjectNode toJson(Finding f) {
        ObjectNode node = MAPPER.createObjectNode().put("text", f.text()).put("status", f.status().name())
                .put("detail", describe(f));
        if (f.count() != null) {
            DatedCount c = f.count();
            ObjectNode source = node.putObject("releve").put("subject", c.getSubject()).put("total", c.getTotal())
                    .put("criteria", c.getCriteria()).put("command", c.getCommand()).put("atLabel", when(c.getTakenAt()));
            if (f.group() != null) {
                source.put("group", f.group());
            }
            if (c.getChangeNote() != null) {
                source.put("change", c.getChangeNote());
            }
            List<String> counted = CountListing.fromJson(c.getElements()).stream()
                    .filter(e -> f.group() == null || f.group().equals(e.group())).map(CountListing.Element::text).toList();
            ArrayNode elements = source.putArray("elements");
            counted.stream().limit(SHOWN_ELEMENTS).forEach(elements::add);
            source.put("moreElements", Math.max(0, counted.size() - SHOWN_ELEMENTS));
        }
        return node;
    }
}
