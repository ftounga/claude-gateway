package fr.claudegateway.atelier.releve;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import fr.claudegateway.atelier.releve.CountCheck.Known;
import fr.claudegateway.atelier.releve.CountClaims.Claim;
import fr.claudegateway.atelier.sends.MessageBlocks;

/**
 * <b>Les messages déjà envoyés qui portaient un ancien total</b> (F-314 / SF-314-02), et la rectification proposée.
 * Rien n'est envoyé. Aucune IA ne rédige ni ne juge. Pur.
 */
final class SentTotals {

    static final int MAX_PROPOSALS = 3;
    /** Sans relevé d'alors, un petit nombre est trop souvent une partie. */
    private static final int MIN_UNPROVEN = 4;

    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");
    private static final DateTimeFormatter SENT = DateTimeFormatter.ofPattern("dd/MM 'à' HH:mm");
    private static final DateTimeFormatter SENT_EN = DateTimeFormatter.ofPattern("d MMMM 'at' HH:mm", Locale.ENGLISH);
    private static final Pattern ENGLISH = Pattern.compile("(?i)(?<!\\p{L})(?:the|is|are|and|for|with|please|have)(?!\\p{L})");
    private static final Pattern FRENCH = Pattern.compile("(?i)(?<!\\p{L})(?:le|la|les|des|est|sont|et|pour|avec|une?)(?!\\p{L})");

    /** Un message parti : son envoi, son destinataire ({@code null} inconnu), son corps. */
    record Sent(UUID id, String recipient, OffsetDateTime sentAt, String body) {
    }

    /**
     * Un message parti qui portait un ancien total. {@code proven} : un relevé d'alors donnait ce nombre, compté
     * autrement ; sinon les mots seuls le disent, et le message est à vérifier.
     */
    record Outdated(Sent sent, String claim, DatedCount count, boolean proven) {
    }

    private SentTotals() {
    }

    /**
     * @param fresh  les derniers relevés, un par objet, enregistrés par le tour
     * @param counts tous les relevés récents du poste, le dernier d'abord
     * @param sent   les messages partis, le plus ancien d'abord
     */
    static List<Outdated> find(List<DatedCount> fresh, List<DatedCount> counts, List<Sent> sent) {
        List<Outdated> found = new ArrayList<>();
        for (Known known : CountCheck.known(fresh)) {
            if (!known.latest()) {
                continue;
            }
            for (int i = 0; i < sent.size(); i++) {
                Sent message = sent.get(i);
                if (!message.sentAt().isBefore(known.count().getTakenAt()) || carries(message.body(), known)) {
                    continue;
                }
                Outdated old = outdated(message, known, counts);
                if (old != null && !correctedLater(message, known, sent.subList(i + 1, sent.size()))) {
                    found.add(old);
                }
            }
        }
        return found;
    }

    /** Le compte du message qui n'est plus celui du relevé ; {@code null} s'il n'y en a pas. */
    private static Outdated outdated(Sent message, Known known, List<DatedCount> counts) {
        DatedCount now = known.count();
        List<Claim> claims = CountClaims.of(message.body());
        for (Claim claim : claims) {
            if (claim.subset() || !known.words().contains(claim.noun())) {
                continue;
            }
            double coverage = CountWords.coverage(known.words(), claim.context());
            List<DatedCount> then = counts.stream().filter(c -> !c.getTakenAt().isAfter(message.sentAt()))
                    .filter(c -> c.getTotal() == claim.value())
                    .filter(c -> CountWords.sameSubject(c.getSubject(), now.getSubject())).toList();
            if (!then.isEmpty() && coverage >= 0.5) {
                // Même méthode alors et maintenant : la réalité a bougé, le message était juste à son envoi.
                return then.stream().anyMatch(c -> CountDelta.sameMethod(c, now)) ? null
                        : new Outdated(message, claim.text(), now, true);
            }
            // Aucun relevé alors : l'objet se reconnaît aux mots seuls, donc à tous, et jamais dans un « N sur M ».
            if (then.isEmpty() && coverage == 1 && known.words().size() > 1 && claim.value() >= MIN_UNPROVEN
                    && claims.stream().noneMatch(c -> c.subset() && c.line().equals(claim.line()))) {
                return new Outdated(message, claim.text(), now, false);
            }
        }
        return null;
    }

    private static boolean correctedLater(Sent message, Known known, List<Sent> later) {
        return message.recipient() != null && later.stream().filter(s -> sameRecipient(message.recipient(), s.recipient()))
                .anyMatch(s -> carries(s.body(), known));
    }

    private static boolean carries(String body, Known known) {
        return CountClaims.of(body).stream().anyMatch(c -> CountCheck.matching(c, known) != null);
    }

    static boolean sameRecipient(String a, String b) {
        return a != null && b != null && CountWords.plain(a).strip().equals(CountWords.plain(b).strip());
    }

    /** La section jointe à la réponse ; chaîne vide sans message concerné. */
    static String section(List<Outdated> outdated, String reply) {
        if (outdated.isEmpty()) {
            return "";
        }
        Map<UUID, List<Outdated>> byMessage = new LinkedHashMap<>();
        outdated.forEach(o -> byMessage.computeIfAbsent(o.sent().id(), id -> new ArrayList<>()).add(o));
        StringBuilder text = new StringBuilder("\n\n---\n**Déjà envoyé avec un ancien total** : le dernier relevé donne un "
                + "autre nombre. Rien n'est renvoyé.\n");
        StringBuilder proposals = new StringBuilder();
        int proposed = 0;
        for (List<Outdated> all : byMessage.values()) {
            Sent sent = all.get(0).sent();
            text.append("- ").append(sent.recipient() == null ? "destinataire non indiqué" : "à " + sent.recipient())
                    .append(", le ").append(at(sent, SENT)).append(" : ")
                    .append(String.join(" ; ", all.stream().map(SentTotals::describe).toList()))
                    .append('\n');
            List<Outdated> lines = all.stream().filter(Outdated::proven).toList();
            if (!lines.isEmpty() && !alreadyProposed(sent, lines, reply) && proposed < MAX_PROPOSALS) {
                proposed++;
                proposals.append('\n').append(proposal(sent, lines));
            }
        }
        return text.append(proposals).toString();
    }

    private static String describe(Outdated o) {
        return "« " + o.claim() + " », le relevé du " + CountCheck.when(o.count().getTakenAt()) + " en compte "
                + o.count().getTotal() + (o.proven() ? "" : " (à vérifier : aucun relevé à l'époque)");
    }

    /** Ce que le destinataire lit : l'objet d'un mail, puis le corps. */
    static String textOf(MessageBlocks.Block block) {
        return (block.subject() == null ? "" : block.subject() + "\n") + (block.body() == null ? "" : block.body());
    }

    private static boolean alreadyProposed(Sent sent, List<Outdated> lines, String reply) {
        return MessageBlocks.parse(reply).stream().filter(b -> sameRecipient(b.recipient(), sent.recipient()))
                .anyMatch(b -> lines.stream().allMatch(o -> carries(textOf(b),
                        CountCheck.known(List.of(o.count())).get(0))));
    }

    private static String proposal(Sent sent, List<Outdated> lines) {
        boolean english = matches(ENGLISH, sent.body()) > matches(FRENCH, sent.body());
        StringBuilder text = new StringBuilder("```message\n");
        if (sent.recipient() != null) {
            text.append("À : ").append(sent.recipient().replaceAll("\\s+", " ")).append('\n');
        }
        text.append(english ? "Correction to my message of " + at(sent, SENT_EN) + ":"
                : "Rectification de mon message du " + at(sent, SENT) + " :").append('\n');
        for (Outdated o : lines) {
            String subject = o.count().getSubject().replaceAll("[\\s`]+", " ");
            String day = o.count().getTakenAt().atZoneSameInstant(PARIS).format(english ? SENT_EN : SENT);
            text.append("- ").append(english ? "I wrote “" + o.claim() + "”. The count of " + day + " gives "
                    + o.count().getTotal() + " (" + subject + ")."
                    : "j'indiquais « " + o.claim() + " ». Le relevé du " + day + " en compte " + o.count().getTotal() + " ("
                            + subject + ").").append('\n');
        }
        return text.append("```\n").toString();
    }

    private static String at(Sent sent, DateTimeFormatter format) {
        return sent.sentAt().atZoneSameInstant(PARIS).format(format);
    }

    private static long matches(Pattern pattern, String text) {
        Matcher m = pattern.matcher(text);
        return m.results().count();
    }
}
