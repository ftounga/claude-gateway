package fr.claudegateway.reunion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceExecutionTarget;

/** F-306 / SF-306-01 — la fiche captée à la fin du tour, et seulement là où elle a un sens. */
class MeetingBriefCaptureTest {

    private static final String REPLY = "Fait.\n```fiche-reunion\n# Paiement — fiche du 21/12\n## État\n- ok (20/12, Jira)\n```";

    private final MeetingBriefRepository repository = mock(MeetingBriefRepository.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-21T06:31:00Z"), ZoneOffset.UTC);
    private final MeetingBriefCapture capture = new MeetingBriefCapture(repository, clock);
    private final UUID userId = UUID.randomUUID();

    private static Workspace subjectOnHost() {
        return Workspace.builder().id(UUID.randomUUID()).name("paiement").hostId(UUID.randomUUID())
                .executionTarget(WorkspaceExecutionTarget.RUNNER).projectPath("paiement").build();
    }

    @Test
    void storesTheBriefOfASubjectOnHost() {
        when(repository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        Workspace subject = subjectOnHost();
        UUID messageId = UUID.randomUUID();

        assertThat(capture.capture(userId, subject, messageId, REPLY)).isPresent();

        ArgumentCaptor<MeetingBrief> saved = ArgumentCaptor.forClass(MeetingBrief.class);
        verify(repository).save(saved.capture());
        assertThat(saved.getValue().getUserId()).isEqualTo(userId);
        assertThat(saved.getValue().getWorkspaceId()).isEqualTo(subject.getId());
        assertThat(saved.getValue().getMessageId()).isEqualTo(messageId);
        assertThat(saved.getValue().getContent()).startsWith("# Paiement — fiche du 21/12");
        assertThat(saved.getValue().getProducedAt().toInstant()).isEqualTo(clock.instant());
    }

    @Test
    void ignoresReplyWithoutBriefAndTerminalsThatAreNotSubjects() {
        assertThat(capture.capture(userId, subjectOnHost(), UUID.randomUUID(), "aucune fiche")).isEmpty();
        Workspace hosted = Workspace.builder().id(UUID.randomUUID()).name("bac")
                .executionTarget(WorkspaceExecutionTarget.SANDBOX).build();
        assertThat(capture.capture(userId, hosted, UUID.randomUUID(), REPLY)).isEmpty();
        Workspace hostTerminal = subjectOnHost();
        hostTerminal.setHostTerminal(true);
        assertThat(capture.capture(userId, hostTerminal, UUID.randomUUID(), REPLY)).isEmpty();
        assertThat(capture.capture(null, subjectOnHost(), UUID.randomUUID(), REPLY)).isEmpty();
        verify(repository, never()).save(any());
    }

    @Test
    void aStorageFailureNeverReachesTheTurn() {
        when(repository.save(any())).thenThrow(new IllegalStateException("base indisponible"));
        assertThat(capture.capture(userId, subjectOnHost(), UUID.randomUUID(), REPLY)).isEmpty();
    }
}
