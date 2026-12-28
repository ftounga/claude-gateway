package fr.claudegateway.atelier.releve;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import fr.claudegateway.atelier.AtelierMessage;
import fr.claudegateway.atelier.AtelierMessageRepository;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceExecutionTarget;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.sends.MessageBlockSend;
import fr.claudegateway.atelier.sends.MessageBlockSendRepository;
import fr.claudegateway.mcp.McpSecretFilter;

/** F-314 / SF-314-02 — lecture des envois du poste, un seul signalement, panne, coupe-circuit. Données fictives. */
class SentTotalsServiceTest {

    private static final String SUBJECT = "sites de prod joignables en direct";
    private static final String OLD = "Il reste 10 sites de prod joignables en direct.";

    private final DatedCountRepository counts = mock(DatedCountRepository.class);
    private final MessageBlockSendRepository sends = mock(MessageBlockSendRepository.class);
    private final AtelierMessageRepository messages = mock(AtelierMessageRepository.class);
    private final WorkspaceRepository workspaces = mock(WorkspaceRepository.class);

    private final UUID userId = UUID.randomUUID();
    private final UUID hostId = UUID.randomUUID();
    private final Workspace here = workspace();
    private final Workspace other = workspace();
    private final OffsetDateTime now = OffsetDateTime.now();
    private final Instant turnStart = now.minusMinutes(5).toInstant();
    private final DatedCount before = count(10, now.minusDays(2), "tous les codes", CountDelta.Kind.FIRST);
    private final DatedCount fresh = count(14, now.minusMinutes(1), "code 200", CountDelta.Kind.METHOD);

    @BeforeEach
    void setUp() {
        when(workspaces.findByUserIdAndHostId(userId, hostId)).thenReturn(List.of(here, other));
        recorded(fresh, before);
        sent(OLD);
    }

    @Test
    void aMessageSentFromAnotherTerminalOfTheHostIsNamedAndRemembered() {
        String section = service(true).sectionFor(userId, here, turnStart, "Voici.");

        assertThat(section).contains("à Paul").contains("« 10 sites »").contains("en compte 14").contains("```message");
        verify(sends).findByUserIdAndWorkspaceIdInAndCancelledAtIsNullAndSentAtAfterOrderBySentAtDesc(eq(userId),
                argThat(ids -> ids.size() == 2 && ids.contains(other.getId())), any(), any());
        assertThat(fresh.getFlaggedSends()).isNotBlank();
        assertThat(service(true).sectionFor(userId, here, turnStart, "Voici.")).isEmpty();
    }

    @Test
    void theSameMethodLaterSaysNothingMoreButANewMethodDoes() {
        service(true).sectionFor(userId, here, turnStart, "Voici.");

        recorded(count(15, now, "code 200", CountDelta.Kind.EVOLUTION), fresh, before);
        assertThat(service(true).sectionFor(userId, here, turnStart, "Voici.")).isEmpty();

        recorded(count(16, now, "code 200 ou 302", CountDelta.Kind.METHOD), fresh, before);
        assertThat(service(true).sectionFor(userId, here, turnStart, "Voici.")).contains("en compte 16");
    }

    @Test
    void theOriginalReplyIsReadIncludingTheSubjectOfAMail() {
        MessageBlockSend send = sent("Point du jour.");
        when(messages.findByWorkspaceIdAndUserIdAndIdIn(eq(other.getId()), eq(userId), any())).thenReturn(List.of(
                AtelierMessage.builder().id(send.getMessageId()).content("```mail\nÀ : Paul\nObjet : 10 sites de prod "
                        + "joignables en direct\nPoint du jour.\n```").build()));

        assertThat(service(true).sectionFor(userId, here, turnStart, "Voici.")).contains("« 10 sites »");
    }

    @Test
    void withoutACountTakenInThisTurnNoSentMessageIsRead() {
        assertThat(service(true).sectionFor(userId, here, now.plusMinutes(1).toInstant(), "Voici.")).isEmpty();
        assertThat(service(true).sectionFor(userId, other, turnStart, "Voici.")).isEmpty();
        verifyNoInteractions(sends);
    }

    @Test
    void theSwitchAndTheTeamsTerminalReadNothing() {
        assertThat(service(false).sectionFor(userId, here, turnStart, "Voici.")).isEmpty();
        Workspace teams = mock(Workspace.class);
        when(teams.isRunnerTarget()).thenReturn(true);
        when(teams.isTeamsTerminal()).thenReturn(true);
        assertThat(service(true).sectionFor(userId, teams, turnStart, "Voici.")).isEmpty();
        verifyNoInteractions(counts, sends);
    }

    @Test
    void aDatabaseFailureLeavesTheReplyUnchanged() {
        when(sends.findByUserIdAndWorkspaceIdInAndCancelledAtIsNullAndSentAtAfterOrderBySentAtDesc(any(), any(), any(),
                any())).thenThrow(new IllegalStateException("panne"));

        assertThat(service(true).sectionFor(userId, here, turnStart, "Voici.")).isEmpty();
        verify(counts, never()).saveAll(any());
    }

    private SentTotalsService service(boolean enabled) {
        return new SentTotalsService(new DatedCountService(counts, messages, new McpSecretFilter(), Clock.systemUTC(),
                enabled, 60, 4), counts, sends, messages, workspaces);
    }

    private void recorded(DatedCount... recent) {
        when(counts.findTop200ByUserIdAndHostIdAndTakenAtAfterOrderByTakenAtDesc(eq(userId), eq(hostId), any()))
                .thenReturn(List.of(recent));
    }

    private MessageBlockSend sent(String excerpt) {
        MessageBlockSend send = MessageBlockSend.builder().id(UUID.randomUUID()).userId(userId).workspaceId(other.getId())
                .messageId(UUID.randomUUID()).blockIndex(0).kind(MessageBlockSend.Kind.MESSAGE).recipient("Paul")
                .excerpt(excerpt).sentAt(now.minusDays(1)).build();
        when(sends.findByUserIdAndWorkspaceIdInAndCancelledAtIsNullAndSentAtAfterOrderBySentAtDesc(eq(userId), any(),
                any(), any())).thenReturn(List.of(send));
        return send;
    }

    private DatedCount count(int total, OffsetDateTime at, String criteria, CountDelta.Kind kind) {
        DatedCount count = CountCheckTest.count(SUBJECT, at.toInstant().toString(), CountCheckTest.sites(total));
        count.setWorkspaceId(here.getId());
        count.setCriteria(criteria);
        count.setChangeKind(kind);
        return count;
    }

    private Workspace workspace() {
        Workspace workspace = new Workspace();
        workspace.setId(UUID.randomUUID());
        workspace.setUserId(userId);
        workspace.setHostId(hostId);
        workspace.setExecutionTarget(WorkspaceExecutionTarget.RUNNER);
        return workspace;
    }
}
