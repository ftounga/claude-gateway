package fr.claudegateway.atelier.releve;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import com.fasterxml.jackson.databind.ObjectMapper;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceExecutionTarget;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.runner.channel.RunnerCallResult;
import fr.claudegateway.user.AuthProvider;
import fr.claudegateway.user.User;
import fr.claudegateway.user.UserRepository;
import fr.claudegateway.user.UserRole;

/** F-314 / SF-314-01 — migration, écriture et relecture d'un relevé ; un autre compte ne le voit jamais. */
@SpringBootTest
@ActiveProfiles("test")
class DatedCountRepositoryIntegrationTest {

    private static final String CONTRADICTED = "```message\nIl reste 10 sites ouverts.\n```";

    @Autowired private UserRepository users;
    @Autowired private WorkspaceRepository workspaces;
    @Autowired private DatedCountRepository counts;
    @Autowired private DatedCountService service;

    @Test
    void aCountIsKeptAndNeverSeenByAnotherAccount() throws Exception {
        UUID host = UUID.randomUUID(); // même poste des deux côtés : seul le compte les sépare
        Workspace ada = workspace(host);
        Workspace bob = workspace(host);
        com.fasterxml.jackson.databind.JsonNode input = new ObjectMapper().readTree(
                "{\"command\":\"./liste.sh\",\"releve\":{\"objet\":\"sites ouverts\",\"criteres\":\"code 200\"}}");

        String note = service.record(ada.getUserId(), ada, input,
                new RunnerCallResult(true, "", false, 0, 1L, null, null, null, "a.fr\nb.fr\nété.fr\n", false));

        assertThat(note).startsWith("[Relevé enregistré]");
        assertThat(counts.findTop200ByUserIdAndHostIdAndTakenAtAfterOrderByTakenAtDesc(ada.getUserId(), host,
                java.time.OffsetDateTime.now().minusDays(1))).singleElement().satisfies(c -> {
                    assertThat(c.getTotal()).isEqualTo(3);
                    assertThat(CountListing.fromJson(c.getElements())).extracting(CountListing.Element::text).contains("été.fr");
                });
        // SF-314-03 : l'écart en clair est écrit avec le relevé suivant, et relu.
        service.record(ada.getUserId(), ada, input,
                new RunnerCallResult(true, "", false, 0, 1L, null, null, null, "a.fr\nb.fr\n", false));
        assertThat(counts.findTop200ByUserIdAndHostIdAndTakenAtAfterOrderByTakenAtDesc(ada.getUserId(), host,
                java.time.OffsetDateTime.now().minusDays(1)).get(0).getChangeNote()).contains("(3) : − 1 retiré (été.fr)");
        assertThat(service.check(ada.getUserId(), ada, CONTRADICTED, List.of()).blocks().get(0).findings().get(0).status())
                .isEqualTo(CountCheck.Status.CONTRADICTED);
        assertThat(service.check(bob.getUserId(), bob, CONTRADICTED, List.of()).blocks().get(0).findings().get(0).status())
                .isEqualTo(CountCheck.Status.MISSING);
    }

    private Workspace workspace(UUID host) {
        User owner = users.save(User.builder().email("releve-" + UUID.randomUUID() + "@example.com").emailVerified(true)
                .provider(AuthProvider.LOCAL).role(UserRole.USER).build());
        Workspace saved = workspaces.save(Workspace.builder().userId(owner.getId()).name("Relevés")
                .executionTarget(WorkspaceExecutionTarget.RUNNER).build());
        saved.setHostId(host); // en mémoire : le relevé ne lit que l'identifiant, sans FK sur le poste
        return saved;
    }
}
