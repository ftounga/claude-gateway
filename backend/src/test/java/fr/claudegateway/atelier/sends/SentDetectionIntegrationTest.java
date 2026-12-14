package fr.claudegateway.atelier.sends;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import fr.claudegateway.atelier.AtelierMessage;
import fr.claudegateway.atelier.AtelierMessageRepository;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceExecutionTarget;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.user.AuthProvider;
import fr.claudegateway.user.User;
import fr.claudegateway.user.UserRepository;
import fr.claudegateway.user.UserRole;

/**
 * F-302 / SF-302-01 — « envoyé détecté » sur la base de test : le bloc reconnu est marqué {@code DETECTED} (même
 * chemin que « Marquer envoyé », attente comprise), la note du tour le dit avec « reçus depuis » ; un mail n'est jamais candidat ; un bloc
 * annulé n'est que proposé ; <b>le même texte chez un autre compte n'est jamais touché</b>.
 */
@SpringBootTest
@ActiveProfiles("test")
class SentDetectionIntegrationTest {

    private static final String BODY = "Bonjour Monica, peux-tu valider la demande d'accès à la forge pour Zahi "
            + "avant jeudi ? Merci !";
    private static final String REPLY = "Voici :\n\n```message attente=acces-forge\nÀ : Monica Dupont\n\n" + BODY
            + "\n```\n\nEt le mail :\n```mail\nObjet : Forge\n\n" + BODY + "\n```\n";
    private static final DateTimeFormatter ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm");

    @Autowired private UserRepository userRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private AtelierMessageRepository messageRepository;
    @Autowired private MessageBlockSendRepository sendRepository;
    @Autowired private SentDetectionService detection;
    @Autowired private MessageBlockSendService sendService;

    private User ada;
    private Workspace subject;
    private UUID reply;

    @BeforeEach
    void setUp() {
        ada = seedUser("ada-detect-" + UUID.randomUUID() + "@example.com");
        subject = workspace(ada, "Forge");
        messageRepository.save(AtelierMessage.builder().workspaceId(subject.getId()).userId(ada.getId())
                .role("USER").content("Prépare le message à Monica").build());
        reply = agentMessage(ada, subject, REPLY);
    }

    @Test
    @DisplayName("reconnu : marqué DETECTED, note « Envoyés détectés » avec « reçus depuis »")
    void detectedMarksAndTellsTheAgent() {
        String at = LocalDateTime.now(ZoneId.of("Europe/Paris")).plusMinutes(1).format(ISO);
        String later = LocalDateTime.now(ZoneId.of("Europe/Paris")).plusMinutes(3).format(ISO);

        SentDetectionService.Detection found = detection.detect(ada.getId(), subject, List.of(
                new SentDetectionService.Seen("t1", "Moi", true, at, BODY.replace("jeudi", "vendredi"), null),
                new SentDetectionService.Seen("t2", "DUPONT Monica", false, later, "C'est fait, accès ouvert.", null)),
                "DUPONT Monica (Edenred)");

        assertThat(found.detected()).singleElement().satisfies(item -> {
            assertThat(item.messageId()).isEqualTo(reply);
            assertThat(item.blockIndex()).isZero();
            assertThat(item.score()).isGreaterThanOrEqualTo(75);
        });
        assertThat(found.proposed()).isEmpty(); // le mail n'est pas candidat
        MessageBlockSend send = sendRepository.findByUserIdAndWorkspaceIdAndMessageIdAndBlockIndex(ada.getId(),
                subject.getId(), reply, 0).orElseThrow();
        assertThat(send.getOrigin()).isEqualTo(MessageBlockSend.ORIGIN_DETECTED);
        assertThat(send.getTeamsMessageId()).isEqualTo("t1");
        assertThat(send.getDetectedReceived()).startsWith("1 message(s) de DUPONT Monica (");

        String note = sendService.noteFor(ada.getId(), subject);
        assertThat(note).contains("Envoyés détectés dans la capture Teams")
                .contains("reçus depuis : 1 message(s) de DUPONT Monica")
                .doesNotContain("Messages marqués envoyés par l'utilisateur");

        // Une seconde capture ne le re-marque ni ne le propose.
        assertThat(detection.detect(ada.getId(), subject, List.of(
                new SentDetectionService.Seen("t1", "Moi", true, at, BODY, null)), "DUPONT Monica").isEmpty())
                .isTrue();
    }

    @Test
    @DisplayName("annulé par l'utilisateur, ou destinataire absent du titre : proposé, jamais marqué")
    void cancelledOrOtherRecipientIsOnlyProposed() {
        String at = LocalDateTime.now(ZoneId.of("Europe/Paris")).plusMinutes(1).format(ISO);
        List<SentDetectionService.Seen> seen = List.of(new SentDetectionService.Seen("t1", "Moi", true, at, BODY,
                null));

        assertThat(detection.detect(ada.getId(), subject, seen, "Paul Durand").proposed()).hasSize(1);
        assertThat(sendRepository.findByUserIdAndWorkspaceIdOrderBySentAtAsc(ada.getId(), subject.getId())).isEmpty();

        sendService.mark(ada.getId(), subject.getId(), reply, 0);
        sendService.cancel(ada.getId(), subject.getId(), reply, 0);
        SentDetectionService.Detection again = detection.detect(ada.getId(), subject, seen, "DUPONT Monica");
        assertThat(again.detected()).isEmpty();
        assertThat(again.proposed()).hasSize(1);
    }

    @Test
    @DisplayName("isolation : le même bloc chez un autre compte n'est ni marqué ni proposé")
    void otherAccountUntouched() {
        User bob = seedUser("bob-detect-" + UUID.randomUUID() + "@example.com");
        Workspace bobSubject = workspace(bob, "Forge");
        UUID bobReply = agentMessage(bob, bobSubject, REPLY);
        String at = LocalDateTime.now(ZoneId.of("Europe/Paris")).plusMinutes(1).format(ISO);

        detection.detect(ada.getId(), subject, List.of(new SentDetectionService.Seen("t1", "Moi", true, at, BODY,
                null)), "DUPONT Monica");

        assertThat(sendRepository.findByUserIdAndWorkspaceIdOrderBySentAtAsc(bob.getId(), bobSubject.getId()))
                .isEmpty();
        assertThat(sendRepository.findByUserIdAndWorkspaceIdAndMessageIdAndBlockIndex(ada.getId(), subject.getId(),
                bobReply, 0)).isEmpty();
    }

    // ---- outillage ----

    private User seedUser(String email) {
        return userRepository.save(User.builder().email(email).emailVerified(true).provider(AuthProvider.LOCAL)
                .role(UserRole.USER).build());
    }

    private Workspace workspace(User owner, String name) {
        return workspaceRepository.save(Workspace.builder().userId(owner.getId()).name(name)
                .executionTarget(WorkspaceExecutionTarget.SANDBOX).build());
    }

    private UUID agentMessage(User owner, Workspace workspace, String content) {
        return messageRepository.save(AtelierMessage.builder().workspaceId(workspace.getId()).userId(owner.getId())
                .role("ASSISTANT").content(content).build()).getId();
    }
}
