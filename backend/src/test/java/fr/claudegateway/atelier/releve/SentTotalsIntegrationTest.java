package fr.claudegateway.atelier.releve;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import com.fasterxml.jackson.databind.ObjectMapper;

import fr.claudegateway.atelier.AtelierMessage;
import fr.claudegateway.atelier.AtelierMessageRepository;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceExecutionTarget;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.sends.MessageBlockSend;
import fr.claudegateway.atelier.sends.MessageBlockSendRepository;
import fr.claudegateway.runner.channel.RunnerCallResult;
import fr.claudegateway.runner.host.RunnerHost;
import fr.claudegateway.runner.host.RunnerHostRepository;
import fr.claudegateway.user.AuthProvider;
import fr.claudegateway.user.User;
import fr.claudegateway.user.UserRepository;
import fr.claudegateway.user.UserRole;

/**
 * F-314 / SF-314-02 — un message parti d'un autre terminal du même poste est retrouvé, une seule fois ; celui d'un autre
 * compte n'est jamais lu.
 */
@SpringBootTest
@ActiveProfiles("test")
class SentTotalsIntegrationTest {

    @Autowired private UserRepository users;
    @Autowired private RunnerHostRepository hosts;
    @Autowired private WorkspaceRepository workspaces;
    @Autowired private AtelierMessageRepository messages;
    @Autowired private MessageBlockSendRepository sends;
    @Autowired private DatedCountService datedCounts;
    @Autowired private DatedCountRepository counts;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private SentTotalsService service;

    @Test
    void anOldTotalSentFromAnotherTerminalIsReportedOnceAndNeverAcrossAccounts() throws Exception {
        User ada = user();
        UUID host = host(ada);
        Workspace writer = workspace(ada, host, "Sujet A");
        Workspace counter = workspace(ada, host, "Sujet B");
        send(ada, writer, "Paul", null);
        send(ada, writer, "Annulé", OffsetDateTime.now());
        User bob = user();
        send(bob, workspace(bob, host(bob), "Sujet A"), "Chez Bob", null);
        Instant start = Instant.now().minusSeconds(1);

        // Le relevé d'il y a deux jours, compté autrement : 10.
        count(ada, writer, "tous les codes", 10);
        DatedCount old = counts.findAll().stream().filter(c -> ada.getId().equals(c.getUserId())).findFirst().orElseThrow();
        jdbc.update("update dated_counts set taken_at = ? where id = ?", OffsetDateTime.now().minusDays(2), old.getId());
        count(ada, counter, "code 200", 3);

        assertThat(service.sectionFor(ada.getId(), counter, start, "Voici.")).contains("À : Paul").contains("« 10 sites »")
                .contains("en compte 3").doesNotContain("Chez Bob").doesNotContain("Annulé");
        count(ada, counter, "code 200", 4);
        assertThat(service.sectionFor(ada.getId(), counter, start, "Voici.")).isEmpty();
        assertThat(service.sectionFor(ada.getId(), counter, Instant.now().plusSeconds(60), "Voici.")).isEmpty();
    }

    private void count(User owner, Workspace workspace, String criteria, int total) throws Exception {
        assertThat(datedCounts.record(owner.getId(), workspace, new ObjectMapper().readTree(
                "{\"command\":\"./l.sh\",\"releve\":{\"objet\":\"sites ouverts\",\"criteres\":\"" + criteria + "\"}}"),
                new RunnerCallResult(true, "", false, 0, 1L, null, null, null, String.join("\n", CountCheckTest.sites(total)), false)))
                .startsWith("[Relevé enregistré]");
    }

    private void send(User owner, Workspace workspace, String to, OffsetDateTime cancelledAt) {
        UUID reply = messages.save(AtelierMessage.builder().workspaceId(workspace.getId()).userId(owner.getId())
                .role("ASSISTANT").content("```message\nÀ : " + to + "\nIl reste 10 sites ouverts.\n```").build()).getId();
        sends.save(MessageBlockSend.builder().userId(owner.getId()).workspaceId(workspace.getId()).messageId(reply)
                .blockIndex(0).kind(MessageBlockSend.Kind.MESSAGE).recipient(to).excerpt("Il reste 10 sites ouverts.")
                .sentAt(OffsetDateTime.now().minusDays(1)).cancelledAt(cancelledAt).build());
    }

    private User user() {
        return users.save(User.builder().email("envoi-" + UUID.randomUUID() + "@example.com").emailVerified(true)
                .provider(AuthProvider.LOCAL).role(UserRole.USER).build());
    }

    private UUID host(User owner) {
        return hosts.save(RunnerHost.builder().userId(owner.getId()).name("poste").build()).getId();
    }

    private Workspace workspace(User owner, UUID host, String name) {
        return workspaces.save(Workspace.builder().userId(owner.getId()).name(name).hostId(host).projectPath(name)
                .executionTarget(WorkspaceExecutionTarget.RUNNER).build());
    }
}
