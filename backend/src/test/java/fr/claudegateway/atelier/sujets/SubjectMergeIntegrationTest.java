package fr.claudegateway.atelier.sujets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.OffsetDateTime;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import fr.claudegateway.atelier.AtelierMessage;
import fr.claudegateway.atelier.AtelierMessageRepository;
import fr.claudegateway.atelier.InvalidArchiveException;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceExecutionTarget;
import fr.claudegateway.atelier.WorkspaceNotFoundException;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.WorkspaceService;
import fr.claudegateway.atelier.actions.TerminalAction;
import fr.claudegateway.atelier.actions.TerminalActionKind;
import fr.claudegateway.atelier.actions.TerminalActionRepository;
import fr.claudegateway.atelier.actions.TerminalActionStatus;
import fr.claudegateway.atelier.journey.JourneyMode;
import fr.claudegateway.atelier.journey.JourneyPhase;
import fr.claudegateway.atelier.journey.SubjectJourney;
import fr.claudegateway.atelier.journey.SubjectJourneyChantier;
import fr.claudegateway.atelier.journey.SubjectJourneyChantierRepository;
import fr.claudegateway.atelier.journey.SubjectJourneyRepository;
import fr.claudegateway.atelier.journey.SubjectJourneyService;
import fr.claudegateway.runner.host.RunnerHost;
import fr.claudegateway.runner.host.RunnerHostRepository;
import fr.claudegateway.user.AuthProvider;
import fr.claudegateway.user.User;
import fr.claudegateway.user.UserRepository;
import fr.claudegateway.user.UserRole;

/**
 * F-292 / SF-292-03 sur la base de test : la fusion ne laisse <b>aucun identifiant orphelin</b> — chantiers
 * renumérotés sans collision, attentes rattachées à la cible, source en pierre tombale lisible par id, chaîne
 * aplatie, suppression de la cible qui emporte les pierres tombales ; jamais rien d'un autre compte.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SubjectMergeIntegrationTest {

    @Autowired private UserRepository users;
    @Autowired private RunnerHostRepository hosts;
    @Autowired private WorkspaceRepository workspaces;
    @Autowired private WorkspaceService service;
    @Autowired private SubjectMergeService merger;
    @Autowired private SubjectJourneyRepository journeys;
    @Autowired private SubjectJourneyChantierRepository chantiers;
    @Autowired private SubjectJourneyService journeyService;
    @Autowired private TerminalActionRepository actions;
    @Autowired private AtelierMessageRepository messages;
    @Autowired private JdbcTemplate jdbc;

    private UUID alice;
    private UUID aliceHost;

    @BeforeEach
    void setUp() {
        alice = seedUser().getId();
        aliceHost = seedHost(alice).getId();
    }

    private User seedUser() {
        return users.save(User.builder().email("f292m-" + UUID.randomUUID() + "@example.com").emailVerified(true)
                .provider(AuthProvider.LOCAL).role(UserRole.USER).build());
    }

    private RunnerHost seedHost(UUID userId) {
        return hosts.save(RunnerHost.builder().userId(userId).name("Poste").rootName("dev").os("linux")
                .shell("posix").elevated(false).lastSeenAt(OffsetDateTime.now()).build());
    }

    private Workspace seed(UUID userId, UUID hostId, String name) {
        return workspaces.save(Workspace.builder().userId(userId).name(name).hostId(hostId).projectPath(name)
                .executionTarget(WorkspaceExecutionTarget.RUNNER).build());
    }

    /** Un sujet guidé : chantier 1 clos, chantier 2 ouvert au focus. */
    private void guided(UUID userId, UUID workspaceId, String title) {
        OffsetDateTime now = OffsetDateTime.now();
        chantiers.save(SubjectJourneyChantier.builder().userId(userId).workspaceId(workspaceId).number(1)
                .title(title + " 1").status(SubjectJourneyChantier.CLOSED).openedAt(now).closedAt(now)
                .phase(JourneyPhase.CLOS).build());
        journeys.save(SubjectJourney.builder().userId(userId).workspaceId(workspaceId).mode(JourneyMode.GUIDE)
                .phase(JourneyPhase.EXECUTION).phaseChangedAt(now).planVersion(0).chantierNumber(2)
                .chantierTitle(title + " 2").chantierOpenedAt(now).createdAt(now).updatedAt(now).build());
    }

    private TerminalAction attente(UUID userId, UUID workspaceId, Integer chantier) {
        OffsetDateTime now = OffsetDateTime.now();
        return actions.save(TerminalAction.builder().userId(userId).workspaceId(workspaceId)
                .description("attente " + chantier).kind(TerminalActionKind.ACTION).status(TerminalActionStatus.A_FAIRE)
                .chantierNumber(chantier).createdAt(now).updatedAt(now).build());
    }

    private void message(UUID userId, UUID workspaceId, String content) {
        messages.save(AtelierMessage.builder().userId(userId).workspaceId(workspaceId).role("USER").content(content)
                .createdAt(OffsetDateTime.now()).build());
    }

    @Test
    @DisplayName("Fusion : chantiers renumérotés à la suite, attentes et focus repris, source en pierre tombale")
    void mergeLeavesNoOrphan() {
        Workspace opera = seed(alice, aliceHost, "pentest-opera");
        Workspace pentests = seed(alice, aliceHost, "pentests");
        guided(alice, opera.getId(), "Opera");
        guided(alice, pentests.getId(), "Pentests");
        TerminalAction onChantier2 = attente(alice, opera.getId(), 2);
        TerminalAction loose = attente(alice, opera.getId(), null);
        message(alice, opera.getId(), "rapport opera F001");

        SubjectMergeService.Merged merged = merger.merge(alice, opera.getId(), pentests.getId());

        assertThat(merged.chantiers()).extracting(SubjectJourneyService.Relocation::to).containsExactly(3, 4);
        assertThat(merged.attentes()).isEqualTo(2);
        assertThat(chantiers.findByUserIdAndWorkspaceIdOrderByNumberAsc(alice, pentests.getId()))
                .extracting(SubjectJourneyChantier::getNumber).containsExactly(1, 2, 3, 4);
        assertThat(chantiers.findByUserIdAndWorkspaceIdOrderByNumberAsc(alice, opera.getId())).isEmpty();
        assertThat(actions.findById(onChantier2.getId()).orElseThrow().getWorkspaceId()).isEqualTo(pentests.getId());
        assertThat(actions.findById(onChantier2.getId()).orElseThrow().getChantierNumber()).isEqualTo(4);
        assertThat(actions.findById(loose.getId()).orElseThrow().getWorkspaceId()).isEqualTo(pentests.getId());
        // La cible garde son focus ; le chantier ouvert venu d'Opera s'ajoute aux ouverts.
        SubjectJourney target = journeyService.forTurn(alice, pentests.getId());
        assertThat(target.getChantierNumber()).isEqualTo(2);
        assertThat(target.getOtherOpenChantiers()).extracting(SubjectJourneyChantier::getNumber).containsExactly(4);
        // La source : pierre tombale, lisible par id, absente des listes ; sa conversation reste sur sa ligne.
        Workspace tomb = workspaces.findByIdAndUserId(opera.getId(), alice).orElseThrow();
        assertThat(tomb.getMergedIntoId()).isEqualTo(pentests.getId());
        assertThat(tomb.getArchivedAt()).isNotNull();
        assertThat(service.listByHost(alice, aliceHost)).extracting(Workspace::getId).containsExactly(pentests.getId());
        assertThat(service.trashOfHost(alice, aliceHost)).isEmpty();
        assertThat(service.mergedInto(alice, pentests.getId())).extracting(Workspace::getId).containsExactly(opera.getId());
        assertThat(messages.searchByContentInWorkspaces(java.util.List.of(opera.getId()), alice, "%f001%",
                org.springframework.data.domain.PageRequest.of(0, 5))).hasSize(1);
        // Aucun identifiant orphelin : chaque attente et chaque chantier pointe un sujet existant.
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM terminal_actions a WHERE a.user_id = ? AND NOT EXISTS "
                + "(SELECT 1 FROM workspaces w WHERE w.id = a.workspace_id)", Integer.class, alice)).isZero();
    }

    @Test
    @DisplayName("Déplacer le chantier au focus : la source revient en Libre, la cible sans parcours le prend au focus")
    void moveFocusedChantier() {
        Workspace opera = seed(alice, aliceHost, "pentest-opera");
        Workspace aemi = seed(alice, aliceHost, "pentest-aemi");
        guided(alice, opera.getId(), "Opera");

        SubjectJourneyService.Relocation r = merger.moveChantier(alice, opera.getId(), 2, aemi.getId());

        assertThat(r.to()).isEqualTo(1);
        assertThat(r.open()).isTrue();
        SubjectJourney source = journeyService.forTurn(alice, opera.getId());
        assertThat(source.hasOpenFocus()).isFalse();
        assertThat(source.getMode()).isEqualTo(JourneyMode.LIBRE);
        SubjectJourney target = journeyService.forTurn(alice, aemi.getId());
        assertThat(target.getChantierNumber()).isEqualTo(1);
        assertThat(target.getChantierTitle()).isEqualTo("Opera 2");
        assertThat(target.isGuided()).isTrue();
        assertThat(target.getPhase()).isEqualTo(JourneyPhase.EXECUTION);
        // Un chantier inconnu : refus.
        assertThatThrownBy(() -> merger.moveChantier(alice, opera.getId(), 9, aemi.getId()))
                .isInstanceOf(fr.claudegateway.atelier.journey.InvalidJourneyException.class);
    }

    @Test
    @DisplayName("Chaîne aplatie, suppression de la cible qui emporte les pierres tombales, isolation")
    void chainsAndDeletion() {
        Workspace a = seed(alice, aliceHost, "a");
        Workspace b = seed(alice, aliceHost, "b");
        Workspace c = seed(alice, aliceHost, "c");
        merger.merge(alice, a.getId(), b.getId());
        merger.merge(alice, b.getId(), c.getId());
        assertThat(workspaces.findById(a.getId()).orElseThrow().getMergedIntoId()).isEqualTo(c.getId());
        assertThat(service.mergedInto(alice, c.getId())).extracting(Workspace::getId)
                .containsExactlyInAnyOrder(a.getId(), b.getId());
        // Une pierre tombale ne se fusionne plus.
        assertThatThrownBy(() -> merger.merge(alice, a.getId(), c.getId())).isInstanceOf(InvalidArchiveException.class);

        UUID bob = seedUser().getId();
        Workspace bobs = seed(bob, seedHost(bob).getId(), "x");
        assertThatThrownBy(() -> merger.merge(alice, bobs.getId(), c.getId()))
                .isInstanceOf(WorkspaceNotFoundException.class);
        assertThatThrownBy(() -> merger.merge(bob, bobs.getId(), c.getId()))
                .isInstanceOf(WorkspaceNotFoundException.class);

        service.delete(alice, c.getId());
        assertThat(workspaces.findById(a.getId())).isEmpty();
        assertThat(workspaces.findById(b.getId())).isEmpty();
        assertThat(workspaces.findById(bobs.getId())).isPresent();
    }

    @Test
    @DisplayName("Deux postes différents : refus")
    void sameHostOnly() {
        Workspace a = seed(alice, aliceHost, "a");
        Workspace other = seed(alice, seedHost(alice).getId(), "b");
        assertThatThrownBy(() -> merger.merge(alice, a.getId(), other.getId()))
                .isInstanceOf(InvalidArchiveException.class);
    }
}
