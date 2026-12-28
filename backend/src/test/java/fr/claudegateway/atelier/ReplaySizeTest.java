package fr.claudegateway.atelier;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;

import fr.claudegateway.agent.AgentContentBlock;
import fr.claudegateway.agent.AgentMessage;

/** Taille réelle du rejeu (F-310 / SF-310-02). */
class ReplaySizeTest {

    @Test
    void reasoningToolCallsAndResultsAllCount() {
        long text = ReplaySize.tokensOf(List.of(AgentMessage.userText("x".repeat(2_450))));
        long all = ReplaySize.tokensOf(List.of(AgentMessage.userText("x".repeat(2_450)),
                new AgentMessage("assistant", List.of(
                        new AgentContentBlock.Reasoning("", "s".repeat(24_500)),
                        new AgentContentBlock.ToolUse("t1", "bash",
                                JsonNodeFactory.instance.objectNode().put("command", "c".repeat(2_450))))),
                new AgentMessage("user", List.of(
                        new AgentContentBlock.ToolResult("t1", "r".repeat(49_000), false)))));

        assertThat(text).isBetween(999L, 1_001L);
        assertThat(all).isBetween(32_000L, 32_100L);
    }

    @Test
    void anImageCountsItsVisualTokensNotItsBase64Length() {
        long tokens = ReplaySize.tokensOf(List.of(new AgentMessage("user", List.of(
                new AgentContentBlock.Image("image/png", "A".repeat(2_000_000))))));

        assertThat(tokens).isPositive().isLessThan(10_000L);
    }
}
