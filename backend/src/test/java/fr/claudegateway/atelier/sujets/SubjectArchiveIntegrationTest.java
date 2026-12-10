package fr.claudegateway.atelier.sujets;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.OffsetDateTime;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceExecutionTarget;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.WorkspaceService;
import fr.claudegateway.runner.host.RunnerHost;
import fr.claudegateway.runner.host.RunnerHostRepository;
import fr.claudegateway.user.AuthProvider;
import fr.claudegateway.user.User;
import fr.claudegateway.user.UserRepository;
import fr.claudegateway.user.UserRole;

/**
 * F-292 / SF-292-02, de bout en bout sur la base de test (migration Liquibase comprise) : un sujet à la corbeille
 * disparaît des listes mais se lit par son id ; la restauration le rend ; la purge l'efface à J+30 ; jamais rien
 * d'un autre compte.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SubjectArchiveIntegrationTest {

    @Autowired private UserRepository users;
    @Autowired private RunnerHostRepository hosts;
    @Autowired private WorkspaceRepository workspaces;
    @Autowired private WorkspaceService service;
    @Autowired private SubjectTrashPurge purge;

    private UUID alice;
    private UUID bob;
    private UUID aliceHost;
    private UUID bobHost;

    @BeforeEach
    void setUp() {
        alice = seedUser().getId();
        bob = seedUser().getId();
        aliceHost = seedHost(alice).getId();
        bobHost = seedHost(bob).getId();
    }

    private User seedUser() {
        return users.save(User.builder().email("f290-" + UUID.randomUUID() + "@example.com").emailVerified(true)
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

    @Test
    @DisplayName("Corbeille : absent des listes, lisible par id, restaurable ; isolation user_id")
    void trashHidesFromListsOnly() {
        Workspace aemi = seed(alice, aliceHost, "pentest-aemi");
        Workspace opera = seed(alice, aliceHost, "pentest-opera");
        Workspace bobs = seed(bob, bobHost, "pentest-aemi");

        service.trash(alice, aemi.getId());

        assertThat(service.listByHost(alice, aliceHost)).extracting(Workspace::getId).containsExactly(opera.getId());
        assertThat(workspaces.findByUserIdAndHostId(alice, aliceHost)).extracting(Workspace::getId)
                .doesNotContain(aemi.getId());
        assertThat(service.list(alice)).extracting(Workspace::getId).doesNotContain(aemi.getId());
        assertThat(workspaces.findByIdAndUserId(aemi.getId(), alice)).isPresent();
        assertThat(service.trashOfHost(alice, aliceHost)).extracting(Workspace::getId).containsExactly(aemi.getId());
        assertThat(service.trashOfHost(bob, aliceHost)).isEmpty();
        assertThat(workspaces.findAllIncludingArchived(alice)).extracting(Workspace::getId)
                .contains(aemi.getId(), opera.getId()).doesNotContain(bobs.getId());
        assertThat(service.listByHost(bob, bobHost)).extracting(Workspace::getId).containsExactly(bobs.getId());

        service.restore(alice, aemi.getId());
        assertThat(service.listByHost(alice, aliceHost)).extracting(Workspace::getId)
                .containsExactlyInAnyOrder(aemi.getId(), opera.getId());
    }

    @Test
    @DisplayName("Purge : seule la corbeille de plus de 30 jours est effacée ; le fusionné et le récent restent")
    void purgeAfterThirtyDays() {
        Workspace old = seed(alice, aliceHost, "vieux");
        old.setArchivedAt(OffsetDateTime.now().minusDays(31));
        workspaces.save(old);
        Workspace recent = seed(alice, aliceHost, "recent");
        recent.setArchivedAt(OffsetDateTime.now().minusDays(2));
        workspaces.save(recent);
        Workspace merged = seed(alice, aliceHost, "fusionne");
        merged.setArchivedAt(OffsetDateTime.now().minusDays(60));
        merged.setMergedIntoId(recent.getId());
        workspaces.save(merged);

        purge.purge();

        assertThat(workspaces.findById(old.getId())).isEmpty();
        assertThat(workspaces.findById(recent.getId())).isPresent();
        assertThat(workspaces.findById(merged.getId())).isPresent();
    }

    @Test
    @DisplayName("Suppression du poste : ses sujets archivés partent avec lui")
    void purgeArchivedOfHost() {
        Workspace trashed = seed(alice, aliceHost, "corbeille");
        service.trash(alice, trashed.getId());
        Workspace live = seed(alice, aliceHost, "vivant");

        service.purgeArchivedOfHost(alice, aliceHost);

        assertThat(workspaces.findById(trashed.getId())).isEmpty();
        assertThat(workspaces.findById(live.getId())).isPresent();
    }
}
