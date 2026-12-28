package fr.claudegateway.atelier.actions;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceRepository;

/**
 * La liste des attentes jointe au tour (F-175 / SF-175-02, décision D4) : ce terminal d'abord, puis
 * le reste du poste ; « demandé » dit à qui et depuis quand ; bornée ; vide sans attente.
 */
class TerminalActionTurnNoteTest {

    private final TerminalActionRepository repository = mock(TerminalActionRepository.class);
    private final WorkspaceRepository workspaces = mock(WorkspaceRepository.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-10-04T10:00:00Z"), ZoneOffset.UTC);
    private final OffsetDateTime now = OffsetDateTime.now(clock);

    private final UUID userId = UUID.randomUUID();
    private final UUID hostId = UUID.randomUUID();
    private final UUID here = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();

    private Workspace terminal;
    private TerminalActionTurnNote note;

    @BeforeEach
    void setUp() {
        terminal = new Workspace();
        terminal.setId(here);
        terminal.setHostId(hostId);
        Workspace tfstate = new Workspace();
        tfstate.setName("gitlab-tfstate");
        when(workspaces.findByIdAndUserId(other, userId)).thenReturn(Optional.of(tfstate));
        note = new TerminalActionTurnNote(repository, workspaces, clock);
    }

    private TerminalAction action(UUID workspaceId, String description, TerminalActionStatus status,
                                  int ageDays) {
        return TerminalAction.builder().id(UUID.randomUUID()).userId(userId).workspaceId(workspaceId)
                .hostId(hostId).description(description).kind(TerminalActionKind.ACTION).status(status)
                .createdAt(now.minusDays(ageDays)).updatedAt(now).build();
    }

    @Test
    @DisplayName("aucune attente ouverte : rien — la consigne reste à l'octet près")
    void emptyWhenNothingIsOpen() {
        when(repository.findByUserIdAndHostIdAndStatusIn(userId, hostId, TerminalActionStatus.OPEN_STATES))
                .thenReturn(List.of());
        assertThat(note.noteFor(userId, terminal)).isEmpty();
    }

    @Test
    @DisplayName("ce terminal d'abord, puis le poste ; « demandé » dit à qui, quand, par où")
    void hereFirstThenTheHost() {
        TerminalAction asked = action(here, "Demander le compte forge CAPFM", TerminalActionStatus.DEMANDE, 5);
        asked.setDedupKey("compte-forge-capfm");
        asked.setRequestedAt(now.minusDays(4));
        asked.setRequestedTo("Zahi");
        asked.setChannel("Teams");
        TerminalAction elsewhere = action(other, "Obtenir la dérogation SCP", TerminalActionStatus.A_FAIRE, 9);
        when(repository.findByUserIdAndHostIdAndStatusIn(userId, hostId, TerminalActionStatus.OPEN_STATES))
                .thenReturn(List.of(elsewhere, asked));

        String text = note.noteFor(userId, terminal);

        assertThat(text).startsWith(TerminalActionTurnNote.HEADER).endsWith(TerminalActionTurnNote.FOOTER);
        assertThat(text.indexOf("Ce terminal")).isLessThan(text.indexOf("Ailleurs sur le poste"));
        assertThat(text).contains("DEMANDÉ le 30/09 à Zahi par Teams · attend depuis 4 j")
                .contains("key=compte-forge-capfm")
                .contains("née dans « gitlab-tfstate »")
                .contains("À FAIRE · ouverte depuis 9 j")
                .contains("id=" + elsewhere.getId());
    }

    private void openOnHost(List<TerminalAction> actions) {
        when(repository.findByUserIdAndHostIdAndStatusIn(userId, hostId, TerminalActionStatus.OPEN_STATES))
                .thenReturn(actions);
    }

    /** {@code count} étapes numérotées, la n° 1 inscrite la première, textes longs. */
    private List<TerminalAction> steps(int count, int textLength) {
        List<TerminalAction> steps = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            String head = "Étape " + i + " : ";
            TerminalAction step = action(here, head + "x".repeat(textLength - head.length()),
                    TerminalActionStatus.A_FAIRE, 3);
            step.setCreatedAt(now.minusDays(3).plusSeconds(i));
            steps.add(step);
        }
        return steps;
    }

    @Test
    @DisplayName("cas réel : 14 étapes numérotées, toutes désignées, dans l'ordre 1 → 14, ailleurs après")
    void fourteenStepsAreAllThere() {
        List<TerminalAction> all = steps(14, 300); // la description la plus longue admise
        all.forEach(s -> s.setBlocks("y".repeat(200)));
        all.add(action(other, "Ailleurs", TerminalActionStatus.A_FAIRE, 0));
        java.util.Collections.shuffle(all, new java.util.Random(7));
        openOnHost(all);

        String text = note.noteFor(userId, terminal);

        int previous = -1;
        for (int i = 1; i <= 14; i++) {
            int at = text.indexOf("Étape " + i + " : ");
            assertThat(at).as("étape " + i).isGreaterThan(previous);
            previous = at;
        }
        assertThat(text.length()).isLessThanOrEqualTo(TerminalActionTurnNote.MAX_CHARS_HERE);
        assertThat(text).contains("LISTE COUPÉE").contains("ligne(s) abrégée(s)")
                .contains("1 autre(s) ailleurs sur le poste").contains(TerminalActionToolCatalog.READ)
                .contains("ne demande pas à l'utilisateur");
    }

    @Test
    @DisplayName("14 étapes ordinaires : entières, aucune coupe annoncée, ailleurs après elles")
    void ordinaryStepsAreFull() {
        List<TerminalAction> all = steps(14, 60);
        all.add(0, action(other, "Ailleurs", TerminalActionStatus.A_FAIRE, 0));
        openOnHost(all);

        String text = note.noteFor(userId, terminal);

        assertThat(text).doesNotContain("LISTE COUPÉE").doesNotContain("…");
        assertThat(text.indexOf("Étape 14 : ")).isLessThan(text.indexOf("Ailleurs sur le poste"));
    }

    @Test
    @DisplayName("quand la place manque, l'échéance dépassée garde sa ligne entière")
    void pressingStaysFull() {
        List<TerminalAction> all = steps(30, 300);
        TerminalAction late = all.get(29);
        late.setDueAt(now.toLocalDate().minusDays(2));
        openOnHost(all);

        String text = note.noteFor(userId, terminal);

        assertThat(text).contains(late.getDescription()).contains("ÉCHÉANCE DÉPASSÉE");
        assertThat(text).doesNotContain(all.get(28).getDescription()).contains("Étape 29 : ");
        assertThat(text.length()).isLessThanOrEqualTo(TerminalActionTurnNote.MAX_CHARS_HERE);
    }

    @Test
    @DisplayName("60 attentes : toutes désignées ; 200 : bornée, le reste compté avec l'outil qui le lit")
    void bounded() {
        List<TerminalAction> many = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            many.add(action(here, "Attente numéro " + i + " " + "x".repeat(60), TerminalActionStatus.A_FAIRE, i));
        }
        openOnHost(many.subList(0, 60));
        String sixty = note.noteFor(userId, terminal);
        for (TerminalAction a : many.subList(0, 60)) {
            assertThat(sixty).contains("id=" + a.getId());
        }
        assertThat(sixty.length()).isLessThanOrEqualTo(TerminalActionTurnNote.MAX_CHARS_HERE);

        openOnHost(many);
        String text = note.noteFor(userId, terminal);
        long shown = text.lines().filter(l -> l.startsWith("- [")).count();
        assertThat(text.length()).isLessThanOrEqualTo(TerminalActionTurnNote.MAX_CHARS_HERE);
        assertThat(text).contains((200 - shown) + " autre(s) de ce terminal non montrée(s)")
                .contains(TerminalActionToolCatalog.READ);
    }

    @Test
    @DisplayName("ailleurs sur le poste : bornes d'avant (3 000 caractères, 30 lignes), les plus récentes d'abord")
    void elsewhereKeepsItsBounds() {
        List<TerminalAction> many = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            many.add(action(other, "Attente numéro " + i + " " + "x".repeat(60), TerminalActionStatus.A_FAIRE, i));
        }
        openOnHost(many);

        String text = note.noteFor(userId, terminal);

        assertThat(text.length()).isLessThanOrEqualTo(TerminalActionTurnNote.MAX_CHARS);
        assertThat(text.lines().filter(l -> l.startsWith("- [")).count())
                .isLessThanOrEqualTo(TerminalActionTurnNote.MAX_LINES);
        assertThat(text).contains("Attente numéro 0 ").contains("autre(s) ailleurs sur le poste non montrée(s)")
                .contains("scope=POSTE").doesNotContain("Ce terminal :");
    }

    @Test
    @DisplayName("read_blockers : chaque attente une fois et une seule, page après page, en toutes lettres")
    void readAllPages() {
        List<TerminalAction> all = steps(80, 300);
        TerminalAction far = action(other, "Ailleurs", TerminalActionStatus.A_FAIRE, 0);
        all.add(far);
        openOnHost(all);

        StringBuilder read = new StringBuilder();
        int from = 1;
        int pages = 0;
        while (from > 0) {
            String page = note.readAll(userId, terminal, true, from);
            assertThat(page.length()).isLessThanOrEqualTo(TerminalActionTurnNote.MAX_READ_CHARS + 100);
            read.append(page);
            var next = java.util.regex.Pattern.compile("from=(\\d+)").matcher(page);
            from = next.find() ? Integer.parseInt(next.group(1)) : 0;
            pages++;
        }
        assertThat(pages).isGreaterThan(1);
        for (TerminalAction a : all) {
            assertThat(read.toString().split(java.util.regex.Pattern.quote("id=" + a.getId() + " "), -1)).hasSize(2);
            assertThat(read).contains(a.getDescription());
        }
        assertThat(read).contains("née dans « gitlab-tfstate »").contains("(Fin de la liste.)");
        assertThat(note.readAll(userId, terminal, false, 1)).contains("dans ce terminal : 80");
        assertThat(note.readAll(userId, terminal, false, 99)).contains("rien à partir de 99");
        openOnHost(List.of());
        assertThat(note.readAll(userId, terminal, false, 1)).contains("Aucune attente ouverte");
    }

    @Test
    @DisplayName("terminal hébergé (sans poste) : sa seule liste, jamais une lecture par poste")
    void hostedTerminalReadsItsOwnList() {
        terminal.setHostId(null);
        when(repository.findByUserIdAndWorkspaceIdAndStatusInOrderByCreatedAtAsc(userId, here,
                TerminalActionStatus.OPEN_STATES))
                .thenReturn(List.of(action(here, "Vérifier le droit", TerminalActionStatus.A_FAIRE, 0)));

        assertThat(note.noteFor(userId, terminal)).contains("Vérifier le droit").contains("aujourd'hui");
        verify(repository, never()).findByUserIdAndHostIdAndStatusIn(any(), any(), any());
    }

    @Test
    @DisplayName("une fermeture proposée est signalée dans la ligne")
    void proposalIsShown() {
        TerminalAction proposed = action(here, "Relancer Karim", TerminalActionStatus.A_FAIRE, 1);
        proposed.setProposedStatus(TerminalActionStatus.FAIT);
        when(repository.findByUserIdAndHostIdAndStatusIn(userId, hostId, TerminalActionStatus.OPEN_STATES))
                .thenReturn(List.of(proposed));
        assertThat(note.noteFor(userId, terminal)).contains("fermeture proposée, en attente de confirmation");
    }
}
