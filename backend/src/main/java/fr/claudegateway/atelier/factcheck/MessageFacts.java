package fr.claudegateway.atelier.factcheck;

import java.text.Normalizer;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import fr.claudegateway.atelier.sends.MessageBlocks;

/**
 * <b>Les faits vivants d'un message prêt à partir, et leur lecture</b> (F-304 / SF-304-01).
 *
 * <p>Dans chaque bloc {@code ```message} / {@code ```mail} d'une réponse (découpé par {@link MessageBlocks}, comme
 * l'écran), on repère les faits qui changent avec le temps : heure, date, nombre, clé de ticket, état. Un fait est
 * <b>relu</b> si sa valeur apparaît dans une {@link Source} : un résultat d'outil ou une parole de l'utilisateur de la
 * fenêtre (une heure, compromis PO du 20/12). Sinon il est <b>non relu</b>.</p>
 *
 * <p>Reconnaissance <b>littérale</b>, assumée : une valeur présente par hasard dans une sortie passe pour relue ; une
 * valeur qui n'apparaît nulle part ne passe jamais. Aucune IA ne juge. Pur et déterministe.</p>
 */
public final class MessageFacts {

    /** Au plus ce nombre de faits contrôlés par bloc. */
    static final int MAX_FACTS_PER_BLOCK = 12;
    /** Au plus ce nombre de blocs contrôlés par réponse. */
    static final int MAX_BLOCKS = 8;

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd/MM HH:mm");
    /** Champ du relevé du tour (colonne {@code terminal_json}) qui porte le verdict, lu par l'écran (SF-304-03). */
    public static final String REPORT_FIELD = "factCheck";

    /** Nature d'un fait vivant. */
    public enum Kind {
        HEURE("heure"), DATE("date"), NOMBRE("nombre"), TICKET("ticket"), ETAT("état");

        private final String label;

        Kind(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /**
     * Un fait repéré dans un bloc.
     *
     * @param kind sa nature
     * @param text tel qu'écrit (ou la forme canonique d'un état)
     * @param key  sa forme normalisée, celle qu'on cherche dans les sources
     */
    public record Fact(Kind kind, String text, String key) {
    }

    /**
     * Ce qui peut prouver un fait : un résultat d'outil ou une parole de l'utilisateur.
     *
     * @param text  le texte lu
     * @param label d'où il vient (« lu par bash », « dit par vous »)
     * @param at    quand
     */
    public record Source(String text, String label, Instant at) {
    }

    /** Un fait relu, avec sa source et l'heure de lecture (point 1 du PO : « chaque fait porte sa date et sa source »). */
    public record Checked(Kind kind, String text, String source, Instant at) {
    }

    /**
     * Un message déjà ENVOYÉ depuis le poste (F-304 / SF-304-02, F-312 / SF-312-01).
     *
     * @param title     son libellé
     * @param recipient à qui, {@code null} si inconnu
     * @param terminal  le terminal d'où il est parti, {@code null} pour le terminal courant
     */
    public record Sent(String title, Instant sentAt, String body, String recipient, String terminal) {
    }

    /** Seuil de similarité au-delà duquel un bloc repropose un message déjà envoyé : celui de F-302. */
    public static final double DUPLICATE_FLOOR = 0.75;

    /**
     * Le verdict d'un bloc : ses faits non relus, ses faits relus, le message déjà ENVOYÉ qu'il repropose
     * (SF-304-02), ce qui manque à une relance (F-312 / SF-312-02) et le constat posé sans seconde voie ni témoin
     * (SF-312-03), {@code null} sinon.
     */
    public record BlockVerdict(int index, String title, List<Fact> unverified, List<Checked> verified,
            Sent alreadySent, FollowUps.FollowUp followUp, String singleFinding) {

        /** Des faits à relire ou un message déjà parti : ce que nomme le bandeau de la réponse. */
        boolean hasFactIssues() {
            return !unverified.isEmpty() || alreadySent != null;
        }

        /** De quoi relancer l'agent. Ni une relance invérifiable ni un constat seul n'en sont : l'écran le dit. */
        public boolean hasIssues() {
            return hasFactIssues() || followUp != null && followUp.actionable();
        }
    }

    /** Le verdict d'une réponse : un élément par bloc message/mail contrôlé. */
    public record Verdict(List<BlockVerdict> blocks) {

        public static final Verdict EMPTY = new Verdict(List.of());

        public boolean hasIssues() {
            return blocks.stream().anyMatch(BlockVerdict::hasIssues);
        }

        public int unverifiedCount() {
            return blocks.stream().mapToInt(b -> b.unverified().size()).sum();
        }

        public int followUpCount() {
            return (int) blocks.stream().filter(b -> b.followUp() != null).count();
        }

        public int findingCount() {
            return (int) blocks.stream().filter(b -> b.singleFinding() != null).count();
        }

        /** Le même verdict, chaque bloc complété (par rang) de ce qui manque à sa relance et de son constat. */
        Verdict with(Map<Integer, FollowUps.FollowUp> followUps, Map<Integer, String> findings) {
            return followUps.isEmpty() && findings.isEmpty() ? this : new Verdict(blocks.stream().map(b ->
                    new BlockVerdict(b.index(), b.title(), b.unverified(), b.verified(), b.alreadySent(),
                            followUps.get(b.index()), findings.get(b.index()))).toList());
        }

        public int duplicateCount() {
            return (int) blocks.stream().filter(b -> b.alreadySent() != null).count();
        }
    }

    private MessageFacts() {
    }

    // ------------------------------------------------------------------ extraction

    private static final Pattern URL = Pattern.compile("(?i)\\b(?:https?://|www\\.)\\S+");
    private static final Pattern TICKET = Pattern.compile("(?<![A-Za-z0-9_-])([A-Z][A-Z0-9]{1,9}-\\d{1,6})(?![\\d])");
    /** Préfixes qui ressemblent à une clé de ticket sans en être une (normes, algorithmes). */
    private static final java.util.Set<String> NOT_TICKETS = java.util.Set.of("UTF", "SHA", "ISO", "AES", "RSA", "TLS",
            "SSL", "HTTP", "IPV", "MD", "RFC", "COVID", "PEP", "ECMA", "EC", "WPA", "PCI", "UTC", "GMT", "CET", "CEST");
    private static final Pattern ISO_DATE = Pattern.compile("(?<!\\d)(20\\d{2})-(\\d{2})-(\\d{2})(?!\\d)");
    private static final Pattern FR_DATE = Pattern.compile("(?<![\\d/])(\\d{1,2})/(\\d{1,2})(?:/(\\d{2,4}))?(?![\\d/])");
    private static final Pattern HOUR = Pattern.compile(
            "(?<![\\d:,.])([01]?\\d|2[0-3])\\s?(?:[:hH]\\s?([0-5]\\d)(?::[0-5]\\d)?|[hH])(?![\\d\\p{L}])");
    private static final Pattern N_SUR_M = Pattern.compile("(?<![\\d.,])(\\d+)\\s+sur\\s+(\\d+)(?![\\d])");
    private static final Pattern PERCENT = Pattern.compile("(?<![\\d.,])(\\d+(?:[.,]\\d+)?)\\s?%");
    private static final Pattern NUMBER = Pattern.compile("(?<![\\d\\p{L}.,/:-])(\\d{2,})(?![\\d\\p{L}%])");

    /** « 7 sites sur 9 » : le total, quand il n'a qu'un chiffre (à deux chiffres, {@link #NUMBER} le prend). */
    private static final Pattern N_NOM_SUR_M = Pattern.compile(
            "(?<![\\d.,])\\d+\\s+(\\p{L}{2,})\\s+sur\\s+(\\d)(?![\\d.,/:%])"
                    + "(?!\\s+(?:heure|jour|semaine|mois|an|day|hour|week|month|year)s?(?!\\p{L}))");
    /** « 7 sites », « 7 nouveaux sites » : un compte à un chiffre n'est un fait qu'avec ce qu'il compte. */
    private static final Pattern COUNT = Pattern.compile(
            "(?<![\\d\\p{L}.,/:-])([2-9])\\s+(\\p{L}{2,})(?:\\s+(\\p{L}{2,}))?");
    private static final java.util.Set<String> COUNT_ADJECTIVES = java.util.Set.of("nouveaux", "nouvelles", "autres",
            "derniers", "dernieres", "premiers", "premieres", "grands", "grandes", "petits", "petites");
    /** Pas des comptes mesurés : durées, plan du message lui-même, mots-outils finissant par s ou x. */
    private static final java.util.Set<String> NOT_COUNTED = java.util.Set.of("secondes", "minutes", "heures", "jours",
            "semaines", "mois", "ans", "annees", "seconds", "hours", "days", "weeks", "months", "years",
            "mars", "actions", "points", "questions", "options", "choix", "etapes",
            "propositions", "raisons", "fois", "puis", "sans", "sous", "dans", "des", "les", "aux", "mais", "vers",
            "tres", "plus", "moins", "pas", "alors", "apres", "depuis", "lors", "nous", "vous", "ils", "elles", "deux");
    private static final List<String> DIGIT_WORDS = List.of("zero", "une?", "deux", "trois", "quatre", "cinq", "six",
            "sept", "huit", "neuf");

    /** Un état : forme canonique, motif français (texte sans accents, en minuscules), équivalents anglais. */
    private record State(String canonical, Pattern french, List<String> english) {
    }

    private static State state(String canonical, String frenchRegex, String... english) {
        return new State(canonical, Pattern.compile("(?<![\\p{L}])(?:" + frenchRegex + ")(?![\\p{L}])"),
                List.of(english));
    }

    private static final List<State> STATES = List.of(
            state("c'est fait", "c['’]est fait|(?:est|sont|a ete|ont ete) faite?s?|faites?", "done"),
            state("terminé", "terminee?s?", "done", "completed", "finished", "closed"),
            state("en cours", "en cours", "in progress", "in_progress", "running", "ongoing"),
            state("ouvert", "ouverte?s?", "open", "opened", "listening"),
            state("fermé", "fermee?s?", "closed"),
            state("expiré", "expiree?s?", "expired"),
            state("bloqué", "bloquee?s?", "blocked"),
            state("pas de date", "pas de date|aucune date|sans date|pas donne de date"),
            state("livré", "livree?s?", "delivered", "released"),
            state("déployé", "deployee?s?", "deployed"),
            state("résolu", "resolue?s?", "resolved"),
            state("corrigé", "corrigee?s?", "fixed"),
            state("appliqué", "appliquee?s?", "applied"),
            state("validé", "validee?s?", "validated", "approved"),
            state("annulé", "annulee?s?", "cancelled", "canceled"),
            state("reporté", "reportee?s?", "postponed", "rescheduled"),
            state("en attente", "en attente", "pending", "waiting", "on hold"),
            state("en production", "en prod(?:uction)?", "production"));

    /** Les faits vivants d'un texte de message, distincts, dans l'ordre, bornés. */
    public static List<Fact> factsOf(String text) {
        Map<String, Fact> facts = new LinkedHashMap<>();
        if (text == null || text.isBlank()) {
            return List.of();
        }
        StringBuilder work = new StringBuilder(URL.matcher(text).replaceAll(" "));
        collect(work, TICKET, facts, m -> NOT_TICKETS.contains(m.group(1).substring(0, m.group(1).indexOf('-')))
                ? null : new Fact(Kind.TICKET, m.group(1), m.group(1).toUpperCase(Locale.ROOT)));
        collect(work, ISO_DATE, facts, m -> dateFact(m.group(0), m.group(3), m.group(2)));
        collect(work, FR_DATE, facts, m -> dateFact(m.group(0), m.group(1), m.group(2)));
        collect(work, HOUR, facts, m -> {
            int hour = Integer.parseInt(m.group(1));
            String minutes = m.group(2) == null ? "00" : m.group(2);
            return new Fact(Kind.HEURE, m.group(0).strip(), String.format("%02d:%s", hour, minutes));
        });
        collect(work, N_SUR_M, facts, null);
        collect(work, PERCENT, facts, m -> new Fact(Kind.NOMBRE, m.group(0).strip(),
                m.group(1).length() == 1 ? m.group(1) + " %" : m.group(1)));
        Matcher total = N_NOM_SUR_M.matcher(work);
        while (total.find()) {
            put(facts, new Fact(Kind.NOMBRE, "sur " + total.group(2), total.group(2) + " " + stem(total.group(1))));
        }
        collect(work, COUNT, facts, MessageFacts::countFact);
        collect(work, NUMBER, facts, m -> {
            String n = m.group(1);
            if (n.length() == 4 && (n.startsWith("19") || n.startsWith("20"))) {
                return null; // une année
            }
            return new Fact(Kind.NOMBRE, n, n);
        });
        String plain = plain(text);
        for (State s : STATES) {
            if (s.french().matcher(plain).find()) {
                put(facts, new Fact(Kind.ETAT, s.canonical(), s.canonical()));
            }
        }
        List<Fact> out = new ArrayList<>(facts.values());
        return out.size() > MAX_FACTS_PER_BLOCK ? List.copyOf(out.subList(0, MAX_FACTS_PER_BLOCK)) : List.copyOf(out);
    }

    /** « 7 sites » ⇒ clé « 7 site » ; {@code null} si le mot qui suit n'est pas une chose comptée. */
    private static Fact countFact(Matcher m) {
        boolean adjective = COUNT_ADJECTIVES.contains(plain(m.group(2)));
        if (adjective && m.group(3) != null && isCountedNoun(m.group(3))) {
            return new Fact(Kind.NOMBRE, m.group(1) + " " + m.group(2) + " " + m.group(3),
                    m.group(1) + " " + stem(m.group(3)));
        }
        return isCountedNoun(m.group(2))
                ? new Fact(Kind.NOMBRE, m.group(1) + " " + m.group(2), m.group(1) + " " + stem(m.group(2))) : null;
    }

    /** Un pluriel (s, x) ou un sigle (« 7 VM »), hors durées et mots-outils. « Phase 2 terminée » n'en est pas un. */
    private static boolean isCountedNoun(String word) {
        String w = plain(word);
        boolean acronym = word.equals(word.toUpperCase(Locale.ROOT));
        return !NOT_COUNTED.contains(w) && (acronym || w.length() >= 3 && (w.endsWith("s") || w.endsWith("x")));
    }

    private static String stem(String noun) {
        String w = plain(noun);
        return w.length() > 3 && (w.endsWith("s") || w.endsWith("x")) ? w.substring(0, w.length() - 1) : w;
    }

    /** Clé d'un nombre à un chiffre : exige plus qu'un chiffre isolé dans la source. */
    private static Fact bareNumber(String n) {
        return new Fact(Kind.NOMBRE, n, n.length() == 1 ? n + " " : n);
    }

    private static Fact dateFact(String written, String day, String month) {
        int d = Integer.parseInt(day);
        int mo = Integer.parseInt(month);
        if (d < 1 || d > 31 || mo < 1 || mo > 12) {
            return null;
        }
        return new Fact(Kind.DATE, written, String.format("%02d/%02d", d, mo));
    }

    private static void collect(StringBuilder work, Pattern pattern, Map<String, Fact> facts,
            java.util.function.Function<Matcher, Fact> toFact) {
        Matcher m = pattern.matcher(work);
        List<int[]> spans = new ArrayList<>();
        while (m.find()) {
            if (toFact == null) { // « N sur M » : deux nombres
                put(facts, bareNumber(m.group(1)));
                put(facts, bareNumber(m.group(2)));
                spans.add(new int[] {m.start(), m.end()});
                continue;
            }
            Fact fact = toFact.apply(m);
            if (fact != null) {
                put(facts, fact);
                spans.add(new int[] {m.start(), m.end()});
            }
        }
        for (int[] span : spans) { // masqué : un fait n'est compté qu'une fois, sous sa nature la plus précise
            for (int i = span[0]; i < span[1]; i++) {
                work.setCharAt(i, ' ');
            }
        }
    }

    private static void put(Map<String, Fact> facts, Fact fact) {
        facts.putIfAbsent(fact.kind() + "|" + fact.key(), fact);
    }

    /** Minuscules, sans accents : la forme sur laquelle on compare les états. */
    static String plain(String text) {
        String t = Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        return t.toLowerCase(Locale.ROOT);
    }

    // ------------------------------------------------------------------ lecture

    /**
     * Le verdict d'une réponse : chaque bloc message/mail, ses faits relus (avec source) et non relus.
     *
     * @param reply            la réponse qui sera rendue
     * @param sources          résultats d'outils et paroles de l'utilisateur de la fenêtre
     * @param utcOffsetHours   décalage de Paris à l'UTC le jour du tour (1 ou 2) : une API de tickets répond en UTC
     */
    public static Verdict check(String reply, List<Source> sources, int utcOffsetHours) {
        return check(reply, sources, List.of(), utcOffsetHours);
    }

    /**
     * Comme {@link #check(String, List, int)}, et (F-304 / SF-304-02) chaque bloc est comparé aux messages déjà
     * ENVOYÉS du poste : au-delà de {@link #DUPLICATE_FLOOR}, il les repropose.
     */
    public static Verdict check(String reply, List<Source> sources, List<Sent> sent, int utcOffsetHours) {
        List<Sent> safeSent = sent == null ? List.of() : sent;
        List<MessageBlocks.Block> blocks = MessageBlocks.parse(reply);
        if (blocks.isEmpty()) {
            return Verdict.EMPTY;
        }
        List<Source> safeSources = sources == null ? List.of() : sources;
        List<String> plainSources = safeSources.stream().map(s -> plain(s.text())).toList();
        List<BlockVerdict> verdicts = new ArrayList<>();
        for (MessageBlocks.Block block : blocks) {
            if (verdicts.size() >= MAX_BLOCKS) {
                break;
            }
            String text = (block.subject() == null ? "" : block.subject() + "\n")
                    + (block.body() == null ? "" : block.body());
            List<Fact> facts = factsOf(text);
            List<Fact> unverified = new ArrayList<>();
            List<Checked> verified = new ArrayList<>();
            List<Fact> states = new ArrayList<>();
            boolean ticketsAllRead = true;
            boolean hasTicket = false;
            for (Fact fact : facts) {
                if (fact.kind() == Kind.ETAT) {
                    states.add(fact);
                    continue;
                }
                int found = indexOfSource(fact, safeSources, plainSources, utcOffsetHours);
                if (found >= 0) {
                    verified.add(checked(fact, safeSources.get(found)));
                } else {
                    unverified.add(fact);
                }
                if (fact.kind() == Kind.TICKET) {
                    hasTicket = true;
                    ticketsAllRead &= found >= 0;
                }
            }
            for (Fact fact : states) {
                int found = indexOfSource(fact, safeSources, plainSources, utcOffsetHours);
                if (found < 0 && hasTicket && ticketsAllRead) {
                    // L'état d'un ticket relu dans la fenêtre : la lecture du ticket le prouve.
                    found = indexOfTickets(facts, safeSources, plainSources, utcOffsetHours);
                }
                if (found >= 0) {
                    verified.add(checked(fact, safeSources.get(found)));
                } else {
                    unverified.add(fact);
                }
            }
            verdicts.add(new BlockVerdict(block.index(), titleOf(block), List.copyOf(unverified),
                    List.copyOf(verified), duplicateOf(block, safeSent), null, null));
        }
        return new Verdict(List.copyOf(verdicts));
    }

    /**
     * Le message envoyé le plus proche au-delà du seuil, ou {@code null}. Le même texte type adressé à quelqu'un
     * d'autre n'est pas un doublon (F-312 / SF-312-01), ni le message d'origine que ce bloc relance (SF-312-02).
     */
    static Sent duplicateOf(MessageBlocks.Block block, List<Sent> sent) {
        String body = block.body();
        if (body == null || body.isBlank()) {
            return null;
        }
        boolean followUp = FollowUps.isFollowUp(body);
        Sent best = null;
        double bestScore = DUPLICATE_FLOOR;
        for (Sent candidate : sent) {
            if (block.recipient() != null && candidate.recipient() != null
                    && !TeamsExcerpts.overlap(block.recipient(), candidate.recipient())) {
                continue;
            }
            if (followUp && !FollowUps.isFollowUp(candidate.body())) {
                continue;
            }
            double score = fr.claudegateway.atelier.sends.SentDetector.score(body, candidate.body());
            if (score >= bestScore) {
                best = candidate;
                bestScore = score;
            }
        }
        return best;
    }

    /** « déjà ENVOYÉ le 18/12 à 23:44 (« Accès forge ») » */
    public static String describe(Sent sent) {
        StringBuilder text = new StringBuilder("déjà ENVOYÉ");
        if (sent.sentAt() != null) {
            ZonedDateTime at = ZonedDateTime.ofInstant(sent.sentAt(), PARIS);
            text.append(" le ").append(at.format(DateTimeFormatter.ofPattern("dd/MM"))).append(" à ")
                    .append(at.format(DateTimeFormatter.ofPattern("HH:mm")));
        }
        if (sent.title() != null && !sent.title().isBlank()) {
            text.append(" (").append(sent.title()).append(")");
        }
        if (sent.terminal() != null) {
            text.append(", depuis le terminal « ").append(sent.terminal()).append(" »");
        }
        return text.toString();
    }

    private static Checked checked(Fact fact, Source source) {
        return new Checked(fact.kind(), fact.text(), source.label(), source.at());
    }

    private static int indexOfTickets(List<Fact> facts, List<Source> sources, List<String> plainSources, int offset) {
        for (Fact f : facts) {
            if (f.kind() == Kind.TICKET) {
                return indexOfSource(f, sources, plainSources, offset);
            }
        }
        return -1;
    }

    /** Rang de la première source qui contient le fait ; -1 sinon. Les plus récentes sont passées en premier. */
    static int indexOfSource(Fact fact, List<Source> sources, List<String> plainSources, int utcOffsetHours) {
        List<Pattern> patterns = patternsOf(fact, utcOffsetHours);
        for (int i = 0; i < sources.size(); i++) {
            String raw = sources.get(i).text();
            if (raw == null || raw.isEmpty()) {
                continue;
            }
            String target = fact.kind() == Kind.ETAT || isSingleDigit(fact) ? plainSources.get(i) : raw;
            for (Pattern p : patterns) {
                if (p.matcher(target).find()) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static List<Pattern> patternsOf(Fact fact, int utcOffsetHours) {
        List<Pattern> out = new ArrayList<>();
        switch (fact.kind()) {
            case HEURE -> {
                int hour = Integer.parseInt(fact.key().substring(0, 2));
                String mm = fact.key().substring(3);
                out.add(digits("0?" + hour + "\\s?[:hH]\\s?" + mm));
                if (hour < 10) {
                    out.add(digits(String.format("%02d", hour) + "\\s?[:hH]\\s?" + mm));
                }
                if ("00".equals(mm)) {
                    out.add(Pattern.compile("(?<![\\d:])0?" + hour + "\\s?[hH](?![\\d\\p{L}])"));
                }
                int utc = Math.floorMod(hour - utcOffsetHours, 24);
                out.add(digits(String.format("%02d", utc) + ":" + mm));
            }
            case DATE -> {
                int d = Integer.parseInt(fact.key().substring(0, 2));
                int m = Integer.parseInt(fact.key().substring(3));
                out.add(digits("0?" + d + "[/.]0?" + m));
                out.add(digits(String.format("-%02d-%02d", m, d)));
            }
            case TICKET -> out.add(Pattern.compile("(?i)(?<![A-Za-z0-9])" + Pattern.quote(fact.key()) + "(?!\\d)"));
            case NOMBRE -> {
                if (isSingleDigit(fact)) {
                    out.addAll(singleDigitPatterns(fact.key().charAt(0), fact.key().substring(2)));
                } else {
                    out.add(digits(Pattern.quote(fact.key())));
                }
            }
            case ETAT -> {
                for (State s : STATES) {
                    if (s.canonical().equals(fact.key())) {
                        out.add(s.french());
                        for (String en : s.english()) {
                            out.add(Pattern.compile("(?<![\\p{L}])" + Pattern.quote(en) + "(?![\\p{L}])"));
                        }
                    }
                }
            }
            default -> {
            }
        }
        return out;
    }

    private static boolean isSingleDigit(Fact fact) {
        return fact.kind() == Kind.NOMBRE && fact.key().length() >= 2 && fact.key().charAt(1) == ' ';
    }

    /**
     * Un « 7 » isolé est partout (rang, port, version) : il ne prouve rien. Un compte à un chiffre se relit avec ce
     * qu'il compte (« 7 sites », « sept sites », « sites: 7 »), sous un total (« total: 7 »), dans « 7 sur 9 », ou comme
     * sortie d'un comptage (ligne « 7 », « 7 fichier.txt » de {@code wc -l}). Cherché dans la source sans accents.
     */
    private static List<Pattern> singleDigitPatterns(char digit, String noun) {
        String n = "(?<![\\d.,])" + digit + "(?![\\d]|[.,]\\d)";
        if ("%".equals(noun)) {
            return List.of(Pattern.compile("(?<![\\d.,])" + digit + "(?:[.,]0+)?\\s*%"));
        }
        List<Pattern> out = new ArrayList<>();
        if (!noun.isEmpty()) {
            String thing = Pattern.quote(noun);
            out.add(Pattern.compile("(?:" + n + "|(?<!\\p{L})" + DIGIT_WORDS.get(digit - '0') + "(?!\\p{L}))"
                    + "[ \\t]*(?:\\p{L}+[ \\t]+){0,2}" + thing + "[sx]?(?!\\p{L})"));
            out.add(Pattern.compile("(?<!\\p{L})" + thing + "[sx]?[\"' \\t]*[:=|(][\"' \\t|(]*" + n));
        }
        out.add(Pattern.compile("(?<!\\p{L})(?:total|count|nb|nombre|size|length)[\"' \\t]*[:=|][\"' \\t|]*" + n));
        out.add(Pattern.compile(n + "\\s+(?:sur|of)\\s+\\d|\\d\\s+(?:sur|of)\\s+" + n));
        out.add(Pattern.compile("(?m)^[ \\t]*" + digit + "(?:[ \\t]+\\S*[./]\\S*)?[ \\t]*\\r?$"));
        return out;
    }

    private static Pattern digits(String regex) {
        return Pattern.compile("(?<!\\d)" + regex + "(?!\\d)");
    }

    static String titleOf(MessageBlocks.Block block) {
        String nature = block.kind() == fr.claudegateway.atelier.sends.MessageBlockSend.Kind.MAIL ? "mail" : "message";
        StringBuilder title = new StringBuilder(nature).append(" n° ").append(block.index() + 1);
        if (block.subject() != null) {
            title.append(" « ").append(cut(block.subject(), 80)).append(" »");
        }
        if (block.recipient() != null) {
            title.append(" à ").append(cut(block.recipient(), 60));
        }
        return title.toString();
    }

    // ------------------------------------------------------------------ textes

    /** « heure « 14:00 » » */
    public static String describe(Fact fact) {
        return fact.kind().label() + " « " + fact.text() + " »";
    }

    /** La consigne de la relance unique (message côté utilisateur, jamais dans la consigne système). */
    public static String relaunchMessage(Verdict verdict) {
        StringBuilder text = new StringBuilder("[Contrôle des faits de la gateway] Un message prêt à partir pose "
                + "problème. Un fait non relu = rien pendant l'échange (aucun résultat d'outil de moins d'une heure, "
                + "aucune parole de l'utilisateur) ne le contient ; « déjà ENVOYÉ » = ce message est parti, ce n'est "
                + "plus un brouillon :\n");
        appendIssues(text, verdict, true);
        if (verdict.blocks().stream().anyMatch(BlockVerdict::hasFactIssues)) {
            text.append("Relis la source de chaque fait (ticket, fichier, commande, API) AVANT de rendre ce message. Si "
                    + "tu ne peux pas le relire, retire le fait du message ou dis-le non vérifié. Ne repropose pas un "
                    + "message déjà envoyé : s'il faut corriger, écris un NOUVEAU message qui le dit. ");
        }
        if (verdict.followUpCount() > 0) {
            text.append("Avant de relancer quelqu'un, cherche sa réponse : ").append(
                    fr.claudegateway.teamsuia.TeamsUiaToolCatalog.TOOL).append(" lit la conversation Teams ouverte à "
                    + "l'écran, sinon les mails ou le ticket. S'il a répondu, ne le relance pas : tiens compte de sa "
                    + "réponse. Si tu ne trouves rien, rends le message tel quel, l'écran le signalera. ");
        }
        if (verdict.findingCount() > 0) {
            text.append("Un constat (ouvert, fermé, protégé, corrigé…) demande deux voies de lecture et un témoin : "
                    + "refais-le ainsi, ou écris la réserve dans le message. ");
        }
        text.append("Rends ensuite la réponse complète (pas un complément).\n");
        return text.toString();
    }

    /** Le bandeau joint à la réponse quand des faits restent non relus après la relance. */
    public static String banner(Verdict verdict) {
        if (verdict.blocks().stream().noneMatch(BlockVerdict::hasFactIssues)) {
            return "";
        }
        StringBuilder text = new StringBuilder("\n\n---\n**Non vérifié — contrôle des faits** : rien n'a relu ces "
                + "faits pendant l'échange, ou le message est déjà parti. Vérifiez avant d'envoyer :\n");
        appendIssues(text, verdict, false);
        return text.toString();
    }

    /** @param forAgent la relance dit aussi ce qui manque aux relances ; le bandeau, non (l'encart le porte) */
    private static void appendIssues(StringBuilder text, Verdict verdict, boolean forAgent) {
        for (BlockVerdict block : verdict.blocks()) {
            if (!block.hasFactIssues()
                    && !(forAgent && (block.followUp() != null || block.singleFinding() != null))) {
                continue;
            }
            List<String> facts = new ArrayList<>();
            if (block.alreadySent() != null) {
                facts.add(describe(block.alreadySent()));
            }
            block.unverified().stream().map(MessageFacts::describe).forEach(facts::add);
            if (forAgent && block.followUp() != null) {
                facts.add(FollowUps.describe(block.followUp()));
            }
            if (forAgent && block.singleFinding() != null) {
                facts.add("constat sans seconde voie ni témoin : « " + block.singleFinding() + " »");
            }
            text.append("- ").append(block.title()).append(" : ").append(String.join(", ", facts)).append('\n');
        }
    }

    /** Une ligne de journal : des nombres, jamais de contenu. */
    public static String logLine(Verdict verdict, boolean relaunched) {
        return "Contrôle des faits : " + verdict.blocks().size() + " bloc(s), " + verdict.unverifiedCount()
                + " fait(s) non relu(s), " + verdict.duplicateCount() + " doublon(s), "
                + verdict.followUpCount() + " relance(s) sans réponse vérifiée, "
                + verdict.findingCount() + " constat(s) à confirmer, relance="
                + (relaunched ? "oui" : "non");
    }

    /** Range le verdict dans le relevé du tour sous {@link #REPORT_FIELD} ; inchangé sans bloc contrôlé. */
    public static String attachTo(String reportJson, Verdict verdict) {
        if (verdict == null || verdict.blocks().isEmpty()) {
            return reportJson;
        }
        ObjectNode report;
        if (reportJson == null || reportJson.isBlank()) {
            report = MAPPER.createObjectNode();
        } else {
            try {
                JsonNode parsed = MAPPER.readTree(reportJson);
                if (!(parsed instanceof ObjectNode object)) {
                    return reportJson;
                }
                report = object;
            } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
                return reportJson;
            }
        }
        report.set(REPORT_FIELD, toJson(verdict));
        try {
            return MAPPER.writeValueAsString(report);
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            return reportJson;
        }
    }

    /** Le verdict tel que l'écran le lit (relevé du tour et fin de flux) ; {@code null} sans bloc contrôlé. */
    public static JsonNode toJson(Verdict verdict) {
        if (verdict == null || verdict.blocks().isEmpty()) {
            return null;
        }
        ObjectNode check = MAPPER.createObjectNode();
        ArrayNode blocks = check.putArray("blocks");
        for (BlockVerdict b : verdict.blocks()) {
            ObjectNode node = blocks.addObject();
            node.put("index", b.index());
            node.put("title", b.title());
            ArrayNode unverified = node.putArray("unverified");
            for (Fact f : b.unverified()) {
                unverified.addObject().put("kind", f.kind().name()).put("label", f.kind().label()).put("text", f.text());
            }
            if (b.alreadySent() != null) {
                ObjectNode sentNode = node.putObject("alreadySent");
                sentNode.put("title", b.alreadySent().title());
                if (b.alreadySent().terminal() != null) {
                    sentNode.put("terminal", b.alreadySent().terminal());
                }
                if (b.alreadySent().sentAt() != null) {
                    sentNode.put("at", b.alreadySent().sentAt().toString());
                    sentNode.put("atLabel", ZonedDateTime.ofInstant(b.alreadySent().sentAt(), PARIS).format(WHEN));
                }
            }
            if (b.followUp() != null) {
                FollowUps.FollowUp f = b.followUp();
                ObjectNode followUp = node.putObject("followUp").put("state", f.state().name());
                if (f.at() != null) {
                    followUp.put("at", f.at().toString());
                    followUp.put("atLabel", ZonedDateTime.ofInstant(f.at(), PARIS).format(WHEN));
                }
                if (f.terminal() != null) {
                    followUp.put("terminal", f.terminal());
                }
            }
            if (b.singleFinding() != null) {
                node.put("singleFinding", b.singleFinding());
            }
            ArrayNode verified = node.putArray("verified");
            for (Checked c : b.verified()) {
                ObjectNode v = verified.addObject().put("kind", c.kind().name()).put("label", c.kind().label())
                        .put("text", c.text()).put("source", c.source());
                if (c.at() != null) {
                    v.put("at", c.at().toString());
                    v.put("atLabel", ZonedDateTime.ofInstant(c.at(), PARIS).format(WHEN));
                }
            }
        }
        return check;
    }

    private static String cut(String value, int max) {
        String v = value.strip();
        return v.length() > max ? v.substring(0, max) + "…" : v;
    }
}
