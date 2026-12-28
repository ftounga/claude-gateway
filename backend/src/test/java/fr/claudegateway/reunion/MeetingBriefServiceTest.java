package fr.claudegateway.reunion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceExecutionTarget;
import fr.claudegateway.atelier.WorkspaceNotFoundException;
import fr.claudegateway.atelier.WorkspaceService;
import fr.claudegateway.atelier.routine.RoutineDtos.RoutineRequest;
import fr.claudegateway.atelier.routine.RoutineDtos.RoutineRunView;
import fr.claudegateway.atelier.routine.RoutineDtos.RoutineView;
import fr.claudegateway.atelier.routine.RoutineExceptions.RoutineConflictException;
import fr.claudegateway.atelier.routine.RoutineExceptions.RoutineUnsupportedException;
import fr.claudegateway.atelier.routine.RoutinePlanner;
import fr.claudegateway.atelier.routine.RoutineService;
import fr.claudegateway.reunion.ReunionDtos.PrepareResult;
import fr.claudegateway.reunion.ReunionDtos.SubjectView;
import fr.claudegateway.reunion.ReunionExceptions.InvalidReunionRequestException;

/** F-306 / SF-306-01 — programmer et préparer la fiche par les routines existantes, sans rien programmer d'office. */
class MeetingBriefServiceTest {

    private final WorkspaceService workspaces = mock(WorkspaceService.class);
    private final RoutineService routines = mock(RoutineService.class);
    private final RoutinePlanner planner = mock(RoutinePlanner.class);
    private final MeetingBriefRepository briefs = mock(MeetingBriefRepository.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-21T06:31:00Z"), ZoneOffset.UTC);
    private final MeetingBriefService service = new MeetingBriefService(workspaces, routines, planner, briefs, clock);
    private final UUID userId = UUID.randomUUID();
    private final UUID routineId = UUID.randomUUID();
    private Workspace a;
    private Workspace b;

    @BeforeEach
    void setUp() {
        a = subject("a");
        b = subject("b");
        when(workspaces.list(userId)).thenReturn(List.of(b, a));
        for (Workspace workspace : List.of(a, b)) {
            when(workspaces.requireOwned(userId, workspace.getId())).thenReturn(workspace);
        }
    }

    private static Workspace subject(String name) {
        return Workspace.builder().id(UUID.randomUUID()).name(name).hostId(UUID.randomUUID())
                .executionTarget(WorkspaceExecutionTarget.RUNNER).projectPath(name).build();
    }

    private RoutineView routine(Workspace workspace, String instruction, boolean active, boolean proposed,
            RoutineRunView lastRun) {
        return new RoutineView(routineId, workspace.getId(), MeetingBriefInstruction.ROUTINE_NAME, instruction,
                "WEEKDAYS", null, "08:00", "Europe/Paris", new BigDecimal("4.00"), active, proposed, "USER", null,
                null, null, lastRun);
    }

    private RoutineRequest updated(Workspace workspace) {
        ArgumentCaptor<RoutineRequest> request = ArgumentCaptor.forClass(RoutineRequest.class);
        verify(routines).update(eq(userId), eq(workspace.getId()), eq(routineId), request.capture());
        return request.getValue();
    }

    @Test
    void schedulingAnExistingRoutineRefreshesItsInstructionAndKeepsTheUsersBudget() {
        when(routines.list(userId, a.getId())).thenReturn(List.of(routine(a, "vieille consigne", false, false, null)));

        service.schedule(userId, List.of(a.getId()), "07:15");

        RoutineRequest request = updated(a);
        assertThat(request.instruction()).isEqualTo(MeetingBriefInstruction.TEXT);
        assertThat(request.runTime()).isEqualTo("07:15");
        assertThat(request.active()).isTrue();
        assertThat(request.maxRunUsd()).isNull();
        // Le sujet non coché, sans routine, n'en reçoit pas.
        verify(routines, never()).create(any(), any(), any());
    }

    @Test
    void schedulingAcceptsARoutineTheAgentHadProposed() {
        RoutineView proposed = routine(a, MeetingBriefInstruction.TEXT, false, true, null);
        when(routines.list(userId, a.getId())).thenReturn(List.of(proposed));
        when(routines.accept(userId, a.getId(), routineId)).thenReturn(proposed);

        service.schedule(userId, List.of(a.getId()), null);

        verify(routines).accept(userId, a.getId(), routineId);
        assertThat(updated(a).active()).isTrue();
    }

    @Test
    void uncheckingPausesOnlyActiveRoutines() {
        when(routines.list(userId, a.getId()))
                .thenReturn(List.of(routine(a, MeetingBriefInstruction.TEXT, true, false, null)));
        when(routines.list(userId, b.getId()))
                .thenReturn(List.of(routine(b, MeetingBriefInstruction.TEXT, false, false, null)));

        service.schedule(userId, List.of(), null);

        assertThat(updated(a).active()).isFalse();
        verify(routines, never()).update(eq(userId), eq(b.getId()), any(), any());
    }

    @Test
    void preparingNeverSchedulesAndReportsEachRefusal() {
        when(routines.create(eq(userId), eq(a.getId()), any()))
                .thenReturn(routine(a, MeetingBriefInstruction.TEXT, false, false, null));
        UUID otherRoutine = UUID.randomUUID();
        when(routines.list(userId, b.getId())).thenReturn(List.of(new RoutineView(otherRoutine, b.getId(),
                MeetingBriefInstruction.ROUTINE_NAME, "vieille", "WEEKDAYS", null, "08:00", "Europe/Paris",
                BigDecimal.ONE, true, false, "USER", null, null, null, null)));
        when(planner.runNow(userId, b.getId(), otherRoutine))
                .thenThrow(new RoutineConflictException("routine_busy", "Un tour tourne déjà."));

        List<PrepareResult> results = service.prepare(userId, List.of(a.getId(), b.getId(), a.getId()));

        assertThat(results).extracting(PrepareResult::subjectName).containsExactly("a", "b");
        assertThat(results).extracting(PrepareResult::started).containsExactly(true, false);
        assertThat(results.get(1).code()).isEqualTo("routine_busy");
        ArgumentCaptor<RoutineRequest> created = ArgumentCaptor.forClass(RoutineRequest.class);
        verify(routines).create(eq(userId), eq(a.getId()), created.capture());
        assertThat(created.getValue().active()).isFalse();
        assertThat(created.getValue().maxRunUsd()).isEqualByComparingTo("3.00");
        // La consigne est remise à jour, l'activité de la routine ne bouge pas.
        ArgumentCaptor<RoutineRequest> refreshed = ArgumentCaptor.forClass(RoutineRequest.class);
        verify(routines).update(eq(userId), eq(b.getId()), eq(otherRoutine), refreshed.capture());
        assertThat(refreshed.getValue().active()).isTrue();
        assertThat(refreshed.getValue().instruction()).isEqualTo(MeetingBriefInstruction.TEXT);
    }

    @Test
    void preparingAProposedRoutineLeavesItPaused() {
        when(routines.list(userId, a.getId())).thenReturn(List.of(
                routine(a, MeetingBriefInstruction.TEXT, false, true, null)));

        service.prepare(userId, List.of(a.getId()));

        verify(routines).accept(userId, a.getId(), routineId);
        assertThat(updated(a).active()).isFalse();
        verify(planner).runNow(userId, a.getId(), routineId);
    }

    @Test
    void refusesForeignUnsupportedOrTooManySubjectsBeforeTouchingAnything() {
        UUID foreign = UUID.randomUUID();
        when(workspaces.requireOwned(userId, foreign)).thenThrow(new WorkspaceNotFoundException("absent"));
        Workspace terminal = subject("terminal");
        terminal.setHostTerminal(true);
        when(workspaces.requireOwned(userId, terminal.getId())).thenReturn(terminal);

        assertThatThrownBy(() -> service.schedule(userId, List.of(a.getId(), foreign), null))
                .isInstanceOf(WorkspaceNotFoundException.class);
        assertThatThrownBy(() -> service.prepare(userId, List.of(terminal.getId())))
                .isInstanceOf(RoutineUnsupportedException.class);
        assertThatThrownBy(() -> service.schedule(userId,
                Stream.generate(UUID::randomUUID).limit(31).toList(), null))
                .isInstanceOf(InvalidReunionRequestException.class);
        assertThatThrownBy(() -> service.schedule(userId, null, null))
                .isInstanceOf(InvalidReunionRequestException.class);
        assertThatThrownBy(() -> service.schedule(userId, List.of(a.getId()), "abc"))
                .isInstanceOf(InvalidReunionRequestException.class);
        verifyNoInteractions(routines, planner);
    }

    @Test
    void aBriefFromYesterdayIsNotOfTodayAndTheLastRunIsShownInEuros() {
        RoutineRunView run = new RoutineRunView(UUID.randomUUID(), routineId, null, "SCHEDULED", "MISSED_OFFLINE",
                null, null, BigDecimal.ONE, null, null, null, null, null, null, new BigDecimal("0.92"), null);
        when(routines.list(userId, a.getId()))
                .thenReturn(List.of(routine(a, MeetingBriefInstruction.TEXT, true, false, run)));
        // 23:30 à Paris la veille ; et 00:30 à Paris le jour même, encore la veille en UTC.
        when(briefs.findLatestOfEachSubject(userId)).thenReturn(List.of(
                brief(a, "2026-12-20T22:30:00Z"), brief(b, "2026-12-20T23:30:00Z")));

        List<SubjectView> subjects = service.subjects(userId);

        assertThat(subjects).extracting(SubjectView::name).containsExactly("a", "b");
        assertThat(subjects.get(0).lastBrief().ofToday()).isFalse();
        assertThat(subjects.get(1).lastBrief().ofToday()).isTrue();
        assertThat(subjects.get(0).lastRun().status()).isEqualTo("MISSED_OFFLINE");
        assertThat(subjects.get(0).lastRun().costEur()).isEqualByComparingTo("0.92");
    }

    private MeetingBrief brief(Workspace workspace, String producedAt) {
        return MeetingBrief.builder().id(UUID.randomUUID()).userId(userId).workspaceId(workspace.getId())
                .content("# fiche").producedAt(OffsetDateTime.parse(producedAt)).build();
    }
}
