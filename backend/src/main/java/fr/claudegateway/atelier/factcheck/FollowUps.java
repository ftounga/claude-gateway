package fr.claudegateway.atelier.factcheck;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import fr.claudegateway.atelier.sends.MessageBlocks;
import fr.claudegateway.atelier.sends.SentDetector;

/**
 * <b>Relancer quelqu'un sans avoir regardé s'il a répondu</b> (F-312 / SF-312-02). Repère une relance explicite et
 * cherche la réponse dans les conversations Teams lues sur le poste. Pur et déterministe : aucune IA ne juge.
 */
public final class FollowUps {

    /** {@code REPONDU} : la réponse est arrivée ; {@code NON_LU} : personne n'a regardé depuis une heure. */
    public enum State {
        REPONDU, NON_LU
    }

    /**
     * Ce qui manque à une relance pour être prête.
     *
     * @param person   le destinataire, tel qu'écrit
     * @param at       date de la réponse ({@code REPONDU}), sinon {@code null}
     * @param terminal terminal qui a reçu la réponse, {@code null} pour le terminal courant
     * @param excerpt  début de la réponse, pour l'agent
     * @param readable Teams est lisible maintenant sur ce poste : l'agent peut aller voir
     */
    public record FollowUp(State state, String person, Instant at, String terminal, String excerpt,
            boolean readable) {

        /** L'agent n'est relancé que s'il peut y faire quelque chose ; sinon l'écran le dit, sans plus. */
        public boolean actionable() {
            return state == State.REPONDU || readable;
        }
    }

    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("dd/MM 'à' HH:mm").withZone(PARIS);
    static final int MAX_EXCERPT = 200;
    /** En dessous, un message envoyé n'est pas tenu pour l'origine de la relance. */
    private static final double SAME_SUBJECT = 0.5;

    /** Sur le texte sans accents, en minuscules. Première personne seulement : « relancer l'éditeur » n'en est pas. */
    private static final Pattern FOLLOW_UP = Pattern.compile(
            "je (?:reviens|me permets de revenir) vers (?:toi|vous) (?:sur|pour|concernant|au sujet|a propos|suite)"
                    + "|je reviens vers (?:toi|vous) ?:"
                    + "|je (?:te|vous) relance|je me permets de (?:te |vous )?(?:relancer|remonter)"
                    + "|petite? (?:relance|rappel)"
                    + "|(?:sans|pas (?:eu|recu) (?:de|ton|ta|votre)) (?:retour|reponse)(?: de (?:ta|votre) part)?"
                    + " (?:de (?:ta|votre) part|sur mon|a mon)"
                    + "|\\bany (?:news|updates?) (?:on|from|about)|\\b(?:quick|gentle|friendly|kind) (?:reminder|follow-?up)"
                    + "|\\bjust following up|\\bi(?:'m| am) following up");
    private static final Pattern ORIGIN_DATE = Pattern.compile(
            "(?:message|mail|courriel|demande|email|e-mail) (?:du|of|from) (\\d{1,2})/(\\d{1,2})");
    private static final Pattern NO_REPLY = Pattern.compile(
            "(?:pas|rien|jamais|aucune?)\\b.{0,20}(?:repon|retour|nouvelle)|sans (?:reponse|retour)|no (?:reply|answer)");
    private static final Pattern MAIL_FROM = Pattern.compile("(?im)^\\W{0,3}(?:de|from|expediteur|sender)\\W{0,3}:(.{2,120})$");

    private FollowUps() {
    }

    public static boolean isFollowUp(String body) {
        return FOLLOW_UP.matcher(MessageFacts.plain(body).replace('’', '\'')).find();
    }

    /**
     * Ce qui manque à cette relance, ou {@code null} : pas une relance, ou conversation lue dans la fenêtre.
     *
     * @param conversations conversations Teams lues sur le poste, tous terminaux, tour en cours compris
     * @param sources       lectures et paroles de la fenêtre, terminal courant
     * @param sent          messages déjà partis du poste
     * @param windowStart   début de la fenêtre de lecture (une heure)
     */
    public static FollowUp check(MessageBlocks.Block block, List<TeamsExcerpts.Conversation> conversations,
            List<MessageFacts.Source> sources, List<MessageFacts.Sent> sent, Instant windowStart, boolean readable) {
        if (block.recipient() == null || TeamsExcerpts.people(block.recipient()).isEmpty()
                || !isFollowUp(block.body())) {
            return null;
        }
        String to = block.recipient();
        List<TeamsExcerpts.Conversation> direct = conversations.stream()
                .filter(c -> TeamsExcerpts.isDirectWith(c.title(), to)).toList();
        Instant origin = origin(block, sent, windowStart);
        FollowUp reply = null;
        for (TeamsExcerpts.Conversation c : direct) {
            for (int i = 0; i < c.lines().size(); i++) {
                TeamsExcerpts.Line line = c.lines().get(i);
                boolean answers = !line.mine() && line.at() != null && TeamsExcerpts.isFrom(line.author(), to)
                        && (origin == null ? i == c.lines().size() - 1 : line.at().isAfter(origin));
                if (answers && (reply == null || line.at().isAfter(reply.at()))) {
                    reply = new FollowUp(State.REPONDU, to, line.at(), c.terminal(), cut(line.text()), readable);
                }
            }
        }
        List<TeamsExcerpts.Conversation> recent = direct.stream().filter(c -> !c.readAt().isBefore(windowStart))
                .toList();
        if (reply != null) {
            Instant at = reply.at();
            boolean knownHere = recent.stream().anyMatch(c -> c.terminal() == null
                    && c.lines().stream().anyMatch(l -> at.equals(l.at())));
            return knownHere ? null : reply;
        }
        if (!recent.isEmpty() || readElsewhere(sources, to)) {
            return null;
        }
        return new FollowUp(State.NON_LU, to, null, null, null, readable);
    }

    /** Le message relancé : celui qui lui ressemble, sinon la date citée, sinon le dernier envoyé à cette personne. */
    private static Instant origin(MessageBlocks.Block block, List<MessageFacts.Sent> sent, Instant now) {
        List<MessageFacts.Sent> toThem = sent.stream().filter(s -> s.sentAt() != null && s.recipient() != null
                && TeamsExcerpts.overlap(s.recipient(), block.recipient())).toList();
        Comparator<MessageFacts.Sent> latest = Comparator.comparing(MessageFacts.Sent::sentAt);
        return toThem.stream().filter(s -> SentDetector.score(block.body(), s.body()) >= SAME_SUBJECT).max(latest)
                .map(MessageFacts.Sent::sentAt).orElseGet(() -> {
                    Instant cited = citedDate(block.body(), now);
                    return cited != null ? cited : toThem.stream().max(latest).map(MessageFacts.Sent::sentAt).orElse(null);
                });
    }

    private static Instant citedDate(String body, Instant now) {
        Matcher m = ORIGIN_DATE.matcher(MessageFacts.plain(body));
        if (!m.find()) {
            return null;
        }
        try {
            int year = LocalDate.ofInstant(now, PARIS).getYear();
            LocalDate date = LocalDate.of(year, Integer.parseInt(m.group(2)), Integer.parseInt(m.group(1)));
            Instant at = date.atStartOfDay(PARIS).toInstant();
            return at.isAfter(now.plusSeconds(86_400)) ? date.minusYears(1).atStartOfDay(PARIS).toInstant() : at;
        } catch (DateTimeException ex) {
            return null;
        }
    }

    /** Un mail de cette personne lu dans la fenêtre, ou l'utilisateur qui dit qu'elle n'a pas répondu. */
    private static boolean readElsewhere(List<MessageFacts.Source> sources, String to) {
        for (MessageFacts.Source source : sources) {
            if (MessageFactGate.USER_LABEL.equals(source.label())) {
                for (String line : source.text().split("\\R|(?<=[.!?]) ")) {
                    if (NO_REPLY.matcher(MessageFacts.plain(line)).find() && names(line, to)) {
                        return true;
                    }
                }
            } else {
                Matcher m = MAIL_FROM.matcher(source.text());
                while (m.find()) {
                    if (names(m.group(1), to)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Vrai si le texte cite chacun des destinataires par au moins un mot de son nom (3 lettres et plus). */
    private static boolean names(String text, String to) {
        List<String> words = List.of(SentDetector.normalize(text).split(" "));
        return TeamsExcerpts.people(to).stream()
                .allMatch(p -> p.stream().anyMatch(w -> w.length() >= 3 && words.contains(w)));
    }

    private static String cut(String text) {
        String flat = text == null ? "" : text.replaceAll("\\s+", " ").strip();
        return flat.length() > MAX_EXCERPT ? flat.substring(0, MAX_EXCERPT) + "…" : flat;
    }

    /** Pour l'agent, dans la relance unique. */
    static String describe(FollowUp f) {
        if (f.state() == State.REPONDU) {
            return "relance à " + f.person() + ", qui a DÉJÀ RÉPONDU le " + WHEN.format(f.at())
                    + (f.terminal() == null ? "" : " (lu dans le terminal « " + f.terminal() + " »)")
                    + " : « " + f.excerpt() + " »";
        }
        return "relance à " + f.person() + " sans lecture de sa conversation depuis une heure : sa réponse est "
                + "peut-être arrivée";
    }
}
