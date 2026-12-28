package fr.claudegateway.atelier;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.OffsetDateTime;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import fr.claudegateway.agent.AgentTurnMode;

/** F-305 / SF-305-02 — les consignes figées en base : relues et purgées pour leur seul utilisateur et terminal. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class JdbcFrozenSystemStoreTest {

    @Autowired private FrozenSystemStore store;
    @Autowired private WorkspaceService workspaceService;
    @Autowired private WorkspaceRepository workspaces;
    @Autowired private JdbcTemplate jdbc;

    private static FrozenSystem.Text text(String value) {
        return new FrozenSystem.Text(value, 3, 2);
    }

    @Test
    void isReadOnlyByItsOwnerPerTerminalAndMode() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        UUID ws = UUID.randomUUID();
        OffsetDateTime started = OffsetDateTime.now();
        store.freeze(alice, ws, AgentTurnMode.ACT, started, text("consigne d'Alice"));
        store.freeze(bob, ws, AgentTurnMode.ACT, null, text("consigne de Bob"));

        FrozenSystem.Frozen read = store.frozen(alice, ws, AgentTurnMode.ACT);
        assertThat(read.text()).isEqualTo(text("consigne d'Alice"));
        // La frontière relue vaut celle rangée, à l'arrondi de la base près : pas de regel au tour suivant.
        assertThat(FrozenSystem.decide(text("consigne d'Alice"), read, started).action())
                .isEqualTo(FrozenSystem.Action.KEPT);
        assertThat(store.frozen(bob, ws, AgentTurnMode.ACT).text().value()).isEqualTo("consigne de Bob");
        assertThat(store.frozen(bob, ws, AgentTurnMode.ACT).threadStartedAt()).isNull();
        assertThat(store.frozen(alice, ws, AgentTurnMode.ANSWER_PLAN)).isNull();
        assertThat(store.frozen(alice, UUID.randomUUID(), AgentTurnMode.ACT)).isNull();
        assertThat(store.enabled()).isTrue();
    }

    @Test
    void refreezingReplacesTheText() {
        UUID alice = UUID.randomUUID();
        UUID ws = UUID.randomUUID();
        store.freeze(alice, ws, AgentTurnMode.ACT, null, text("avant"));
        store.freeze(alice, ws, AgentTurnMode.ACT, OffsetDateTime.now(), text("après"));
        assertThat(store.frozen(alice, ws, AgentTurnMode.ACT).text().value()).isEqualTo("après");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM atelier_thread_systems WHERE user_id = ?", Integer.class,
                alice)).isEqualTo(1);
    }

    @Test
    void theAccountPurgeSparesTheOthers() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        UUID ws = UUID.randomUUID();
        store.freeze(alice, ws, AgentTurnMode.ACT, null, text("a"));
        store.freeze(alice, ws, AgentTurnMode.ANSWER_PLAN, null, text("a"));
        store.freeze(bob, ws, AgentTurnMode.ACT, null, text("b"));
        assertThat(store.deleteByUserId(alice)).isEqualTo(2);
        assertThat(store.frozen(alice, ws, AgentTurnMode.ACT)).isNull();
        assertThat(store.frozen(bob, ws, AgentTurnMode.ACT)).isNotNull();
    }

    @Test
    void aDeletedTerminalTakesItsFrozenSystemWithIt() {
        UUID alice = UUID.randomUUID();
        UUID ws = workspaces.save(Workspace.builder().userId(alice).name("fige-" + UUID.randomUUID())
                .executionTarget(WorkspaceExecutionTarget.SANDBOX).build()).getId();
        UUID other = UUID.randomUUID();
        store.freeze(alice, ws, AgentTurnMode.ACT, null, text("a"));
        store.freeze(alice, other, AgentTurnMode.ACT, null, text("a"));
        workspaceService.delete(alice, ws);
        assertThat(store.frozen(alice, ws, AgentTurnMode.ACT)).isNull();
        assertThat(store.frozen(alice, other, AgentTurnMode.ACT)).isNotNull();
    }
}
