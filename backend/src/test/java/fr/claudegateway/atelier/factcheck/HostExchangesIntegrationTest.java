package fr.claudegateway.atelier.factcheck;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.OffsetDateTime;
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
import fr.claudegateway.atelier.sends.MessageBlockSend;
import fr.claudegateway.atelier.sends.MessageBlockSendRepository;
import fr.claudegateway.runner.host.RunnerHost;
import fr.claudegateway.runner.host.RunnerHostRepository;
import fr.claudegateway.user.AuthProvider;
import fr.claudegateway.user.User;
import fr.claudegateway.user.UserRepository;
import fr.claudegateway.user.UserRole;

/**
 * F-312 / SF-312-01 — sur la base de test : les échanges de <b>tous les terminaux du poste</b>, archivés compris ;
 * <b>jamais ceux d'un autre poste ni d'un autre compte</b>.
 */
@SpringBootTest
@ActiveProfiles("test")
class HostExchangesIntegrationTest {

    @Autowired private UserRepository users;
    @Autowired private RunnerHostRepository hosts;
    @Autowired private WorkspaceRepository workspaces;
    @Autowired private AtelierMessageRepository messages;
    @Autowired private MessageBlockSendRepository sends;
    @Autowired private HostExchanges exchanges;

    private User ada;
    private UUID host;
    private Workspace current;

    @BeforeEach
    void setUp() {
        ada = user();
        host = host(ada);
        current = terminal(ada, host, "courant");
    }

    @Test
    @DisplayName("un envoi et une capture d'un autre terminal du poste sont vus, terminal nommé")
    void otherTerminalsOfTheHost() {
        Workspace other = terminal(ada, host, "autre");
        other.setArchivedAt(OffsetDateTime.now());
        workspaces.save(other);
        sent(ada, other, "Paul", "Peux-tu ouvrir le flux de la passerelle ?");
        capture(ada, other, "Je l'ai envoyé hier.");
        sent(ada, current, "Zoé", "Merci pour la capture de la règle.");

        HostExchanges.Exchanges found = exchanges.of(ada.getId(), current, Instant.now());

        assertThat(found.sent()).extracting(MessageFacts.Sent::body, MessageFacts.Sent::recipient,
                MessageFacts.Sent::terminal).containsExactlyInAnyOrder(
                org.assertj.core.groups.Tuple.tuple("Peux-tu ouvrir le flux de la passerelle ?", "Paul", "autre"),
                org.assertj.core.groups.Tuple.tuple("Merci pour la capture de la règle.", "Zoé", null),
                org.assertj.core.groups.Tuple.tuple("Je l'ai envoyé hier.", "DURAND Paul", "autre"));
        assertThat(found.conversations()).singleElement().satisfies(c -> {
            assertThat(c.title()).isEqualTo("DURAND Paul");
            assertThat(c.terminal()).isEqualTo("autre");
        });
    }

    @Test
    @DisplayName("isolation : autre poste du compte, autre compte — jamais lus ; envoi annulé ignoré")
    void isolation() {
        Workspace elsewhere = terminal(ada, host(ada), "autre client");
        sent(ada, elsewhere, "Paul", "Message d'un autre poste.");
        capture(ada, elsewhere, "Capture d'un autre poste.");
        User bob = user();
        Workspace bobs = terminal(bob, host(bob), "bob");
        sent(bob, bobs, "Paul", "Message de Bob.");
        capture(bob, bobs, "Capture de Bob.");
        MessageBlockSend cancelled = sent(ada, current, "Paul", "Message annulé.");
        cancelled.setCancelledAt(OffsetDateTime.now());
        sends.save(cancelled);

        assertThat(exchanges.of(ada.getId(), current, Instant.now())).isEqualTo(HostExchanges.Exchanges.EMPTY);
        // Même avec le poste d'autrui sous la main, le compte borne la lecture.
        Workspace forged = Workspace.builder().id(UUID.randomUUID()).userId(ada.getId()).hostId(bobs.getHostId()).build();
        assertThat(exchanges.of(ada.getId(), forged, Instant.now())).isEqualTo(HostExchanges.Exchanges.EMPTY);
    }

    @Test
    @DisplayName("coupe-circuit host-wide=false : le terminal courant seul")
    void hostWideOff() {
        sent(ada, terminal(ada, host, "autre"), "Paul", "Message d'un autre terminal.");
        sent(ada, current, "Paul", "Message d'ici.");
        assertThat(new HostExchanges(workspaces, messages, sends, false).of(ada.getId(), current, Instant.now()).sent())
                .extracting(MessageFacts.Sent::body).containsExactly("Message d'ici.");
    }

    // ---- outillage ----

    private User user() {
        return users.save(User.builder().email("sf312-" + UUID.randomUUID() + "@example.com").emailVerified(true)
                .provider(AuthProvider.LOCAL).role(UserRole.USER).build());
    }

    private UUID host(User owner) {
        return hosts.save(RunnerHost.builder().userId(owner.getId()).name("poste-" + UUID.randomUUID()).build())
                .getId();
    }

    private Workspace terminal(User owner, UUID hostId, String name) {
        return workspaces.save(Workspace.builder().userId(owner.getId()).hostId(hostId).name(name)
                .executionTarget(WorkspaceExecutionTarget.SANDBOX).build());
    }

    private MessageBlockSend sent(User owner, Workspace terminal, String to, String body) {
        UUID reply = messages.save(AtelierMessage.builder().workspaceId(terminal.getId()).userId(owner.getId())
                .role("ASSISTANT").content("```message\nÀ : " + to + "\n" + body + "\n```").build()).getId();
        return sends.save(MessageBlockSend.builder().userId(owner.getId()).workspaceId(terminal.getId())
                .messageId(reply).blockIndex(0).kind(MessageBlockSend.Kind.MESSAGE).recipient(to).excerpt("…")
                .sentAt(OffsetDateTime.now().minusDays(1)).build());
    }

    private void capture(User owner, Workspace terminal, String mine) {
        messages.save(AtelierMessage.builder().workspaceId(terminal.getId()).userId(owner.getId()).role("USER")
                .content("Conversation Teams « DURAND Paul » — 1 nouveau message\n— Moi :\n" + mine).build());
    }
}
