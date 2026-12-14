package fr.claudegateway.atelier.sends;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import fr.claudegateway.atelier.AtelierMessage;
import fr.claudegateway.atelier.AtelierMessageRepository;
import fr.claudegateway.atelier.Workspace;

/**
 * <b>« Envoyé détecté » par la capture Teams</b> (F-302 / SF-302-01).
 *
 * <p>Après une capture 💬 d'un sujet, les messages « Moi » de la capture sont rapprochés des blocs
 * ```` ```message ```` que l'agent a proposés dans ce sujet ({@link SentDetector}). Au-dessus de
 * {@value #MARK_THRESHOLD} : le bloc est marqué envoyé par le mécanisme F-211 (attente liée « Demandée »), origine
 * {@code DETECTED} ; entre {@value #PROPOSE_THRESHOLD} et {@value #MARK_THRESHOLD} : il est seulement proposé.
 * Lecture seule côté Teams : rien n'est fait sur le poste.</p>
 *
 * <p><b>Isolation</b> : l'appelant a déjà vérifié le sujet ({@code requireOwned}) ; les réponses et les envois sont
 * lus sous {@code (workspace_id, user_id)}.</p>
 */
@Service
public class SentDetectionService {

    public static final double MARK_THRESHOLD = 0.75;
    public static final double PROPOSE_THRESHOLD = 0.50;
    static final int CANDIDATE_DAYS = 14;
    static final int MAX_EXCERPT = 140;
    static final int MAX_RECEIVED = 300;

    private static final ZoneId ZONE = ZoneId.of("Europe/Paris");
    private static final DateTimeFormatter SHORT = DateTimeFormatter.ofPattern("dd/MM HH:mm");
    private static final DateTimeFormatter HOUR = DateTimeFormatter.ofPattern("HH:mm");

    /** Un message de la capture, tel que la collecte l'a structuré. */
    public record Seen(String id, String author, boolean mine, String timestampIso, String text,
            String conversation) {
    }

    /** Un bloc reconnu (marqué) ou proposé. */
    public record Item(UUID messageId, int blockIndex, String excerpt, String recipient, int score,
            String conversation, String teamsTime) {
    }

    /** Ce que la capture a reconnu ; {@code null} côté collecte quand il n'y a rien. */
    public record Detection(List<Item> detected, List<Item> proposed) {

        public boolean isEmpty() {
            return detected.isEmpty() && proposed.isEmpty();
        }
    }

    private final AtelierMessageRepository messages;
    private final MessageBlockSendRepository sends;
    private final MessageBlockSendService sendService;
    private final Clock clock;

    public SentDetectionService(AtelierMessageRepository messages, MessageBlockSendRepository sends,
            MessageBlockSendService sendService, Clock clock) {
        this.messages = messages;
        this.sends = sends;
        this.sendService = sendService;
        this.clock = clock;
    }

    /**
     * Rapproche la capture des blocs proposés dans ce sujet, marque ceux qui correspondent, propose les autres.
     *
     * @param workspace    sujet déjà vérifié comme possédé
     * @param defaultTitle titre de la conversation capturée (un message de relevé F-299 porte la sienne)
     */
    @Transactional
    public Detection detect(UUID userId, Workspace workspace, List<Seen> seen, String defaultTitle) {
        List<Seen> mine = seen.stream().filter(s -> s.mine() && s.id() != null && !s.id().isBlank()
                && s.text() != null && !s.text().isBlank()).toList();
        if (mine.isEmpty()) {
            return new Detection(List.of(), List.of());
        }
        Map<String, Block> candidates = candidates(userId, workspace.getId());
        if (candidates.isEmpty()) {
            return new Detection(List.of(), List.of());
        }
        Map<String, Seen> byId = new HashMap<>();
        List<SentDetector.Sent> sent = new ArrayList<>();
        for (Seen s : mine) {
            byId.putIfAbsent(s.id(), s);
            sent.add(new SentDetector.Sent(s.id(), s.text(), localOf(s.timestampIso())));
        }
        List<SentDetector.Candidate> list = candidates.values().stream()
                .map(b -> new SentDetector.Candidate(b.key(), b.block().body(), b.proposedAt())).toList();
        List<Item> detected = new ArrayList<>();
        List<Item> proposed = new ArrayList<>();
        for (SentDetector.Match match : SentDetector.match(list, sent, PROPOSE_THRESHOLD)) {
            Block block = candidates.get(match.candidateKey());
            Seen s = byId.get(match.sentId());
            String conversation = s.conversation() != null && !s.conversation().isBlank() ? s.conversation()
                    : defaultTitle;
            int percent = (int) Math.round(match.score() * 100);
            Item item = new Item(block.messageId(), block.block().index(), excerpt(block.block().body()),
                    block.block().recipient(), percent, conversation, shortTime(s.timestampIso()));
            boolean recipientOk = block.block().recipient() == null
                    || SentDetector.recipientMatches(block.block().recipient(), conversation);
            if (match.score() >= MARK_THRESHOLD && recipientOk && !block.cancelled()) {
                sendService.markDetected(userId, workspace.getId(), block.messageId(), block.block().index(),
                        percent, s.id(), received(s, seen, conversation, defaultTitle));
                detected.add(item);
            } else {
                proposed.add(item);
            }
        }
        return new Detection(List.copyOf(detected), List.copyOf(proposed));
    }

    private record Block(String key, UUID messageId, MessageBlocks.Block block, LocalDateTime proposedAt,
            boolean cancelled) {
    }

    /** Les blocs ```message des réponses récentes du sujet, sans envoi actif. */
    private Map<String, Block> candidates(UUID userId, UUID workspaceId) {
        OffsetDateTime since = OffsetDateTime.now(clock).minusDays(CANDIDATE_DAYS);
        Map<String, MessageBlockSend> known = new HashMap<>();
        for (MessageBlockSend send : sends.findByUserIdAndWorkspaceIdOrderBySentAtAsc(userId, workspaceId)) {
            known.put(send.getMessageId() + "#" + send.getBlockIndex(), send);
        }
        Map<String, Block> out = new HashMap<>();
        for (AtelierMessage message : messages
                .findTop200ByWorkspaceIdAndUserIdAndCreatedAtGreaterThanEqualOrderByCreatedAtDesc(workspaceId,
                        userId, since)) {
            if (!"ASSISTANT".equals(message.getRole()) || message.getId() == null) {
                continue;
            }
            for (MessageBlocks.Block block : MessageBlocks.parse(message.getContent())) {
                if (block.kind() != MessageBlockSend.Kind.MESSAGE) {
                    continue;
                }
                String key = message.getId() + "#" + block.index();
                MessageBlockSend existing = known.get(key);
                if (existing != null && existing.isActive()) {
                    continue;
                }
                LocalDateTime at = message.getCreatedAt() == null ? null
                        : message.getCreatedAt().atZoneSameInstant(ZONE).toLocalDateTime();
                out.put(key, new Block(key, message.getId(), block, at, existing != null));
            }
        }
        return out;
    }

    /** « 2 message(s) de Monica, Paul (14:32, 14:40) » : les autres, après ce message, dans la même conversation. */
    static String received(Seen sent, List<Seen> seen, String conversation, String defaultTitle) {
        LocalDateTime at = localOf(sent.timestampIso());
        if (at == null) {
            return null;
        }
        Set<String> authors = new LinkedHashSet<>();
        List<String> hours = new ArrayList<>();
        int count = 0;
        for (Seen s : seen) {
            String conv = s.conversation() != null && !s.conversation().isBlank() ? s.conversation() : defaultTitle;
            LocalDateTime when = localOf(s.timestampIso());
            if (s.mine() || when == null || !when.isAfter(at) || !java.util.Objects.equals(conv, conversation)) {
                continue;
            }
            count++;
            if (s.author() != null && !s.author().isBlank()) {
                authors.add(s.author().strip());
            }
            if (hours.size() < 3) {
                hours.add(when.format(HOUR));
            }
        }
        if (count == 0) {
            return "aucun message reçu depuis";
        }
        String line = count + " message(s)" + (authors.isEmpty() ? "" : " de " + String.join(", ", authors))
                + " (" + String.join(", ", hours) + (count > hours.size() ? ", …" : "") + ")";
        return line.length() > MAX_RECEIVED ? line.substring(0, MAX_RECEIVED) : line;
    }

    static LocalDateTime localOf(String iso) {
        if (iso == null || iso.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(iso.strip());
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static String shortTime(String iso) {
        return Optional.ofNullable(localOf(iso)).map(t -> t.format(SHORT)).orElse(null);
    }

    private static String excerpt(String body) {
        if (body == null) {
            return "";
        }
        String flat = body.replaceAll("\\s+", " ").strip();
        return flat.length() > MAX_EXCERPT ? flat.substring(0, MAX_EXCERPT) + "…" : flat;
    }
}
