package fr.claudegateway.runner.channel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.WebSocketSession;

/** F-161 / SF-161-06 — Tomcat ferme la socket si le thread qui émet est interrompu. */
class WebSocketRunnerOutboundTest {

    private final WebSocketSession session = mock(WebSocketSession.class);
    private final WebSocketRunnerOutbound outbound = new WebSocketRunnerOutbound(session);

    @AfterEach
    void clearInterrupt() {
        Thread.interrupted();
    }

    @Test
    void anInterruptedThreadSendsWithoutTheFlagAndGetsItBack() throws IOException {
        AtomicReference<Boolean> flagDuringSend = new AtomicReference<>();
        doAnswer(call -> {
            flagDuringSend.set(Thread.currentThread().isInterrupted());
            return null;
        }).when(session).sendMessage(any());

        Thread.currentThread().interrupt();
        outbound.send("{}");

        assertThat(flagDuringSend.get()).isFalse();
        assertThat(Thread.currentThread().isInterrupted()).isTrue();
    }

    @Test
    void theFlagIsRestoredEvenWhenTheSendFails() throws IOException {
        doThrow(new IOException("fermée")).when(session).sendMessage(any());

        Thread.currentThread().interrupt();

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> outbound.send("{}"))
                .isInstanceOf(IOException.class);
        assertThat(Thread.currentThread().isInterrupted()).isTrue();
    }

    @Test
    void anOrdinarySendLeavesTheThreadUninterrupted() throws IOException {
        outbound.send("{}");
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
    }
}
