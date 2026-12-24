package fr.claudegateway.dictation;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import fr.claudegateway.billing.PlanCode;
import fr.claudegateway.billing.Subscription;
import fr.claudegateway.billing.SubscriptionRepository;
import fr.claudegateway.billing.SubscriptionStatus;
import fr.claudegateway.runner.RunnerTokenService;
import fr.claudegateway.runner.host.RunnerHost;
import fr.claudegateway.runner.host.RunnerHostRepository;
import fr.claudegateway.teams.meeting.stt.TranscriptionProvider;
import fr.claudegateway.teams.meeting.stt.TranscriptionProvider.SegmentTranscript;
import fr.claudegateway.teams.meeting.stt.TranscriptionProvider.TimedSegment;
import fr.claudegateway.teams.meeting.stt.TranscriptionProviderException;
import fr.claudegateway.user.AuthProvider;
import fr.claudegateway.user.User;
import fr.claudegateway.user.UserRepository;
import fr.claudegateway.user.UserRole;

/** F-309 / SF-309-01 : la tranche d'audio d'un poste, ses gardes et son relais. */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@TestPropertySource(properties = "app.stt.max-audio-bytes=64")
class RunnerTranscriptionApiIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository users;
    @Autowired private RunnerHostRepository hosts;
    @Autowired private RunnerTokenService tokens;
    @Autowired private SubscriptionRepository subscriptions;
    @MockBean private TranscriptionProvider provider;

    private String entitled;
    private String without;

    @BeforeEach
    void setUp() {
        entitled = token(true);
        without = token(false);
    }

    @Test
    @DisplayName("nominal : les répliques horodatées reviennent")
    void segments() throws Exception {
        when(provider.transcribeSegments(any(), eq("audio/mpeg"), any()))
                .thenReturn(new SegmentTranscript(List.of(new TimedSegment(1.5, 2, "Bonjour")), "fr"));
        send(entitled, "audio/mpeg", 10).andExpect(status().isOk())
                .andExpect(jsonPath("$.segments[0].start").value(1.5))
                .andExpect(jsonPath("$.segments[0].text").value("Bonjour"));
    }

    @Test
    @DisplayName("jeton, droit, format, taille, vide : refusés sans qu'aucun octet ne parte")
    void refusals() throws Exception {
        send("faux", "audio/mpeg", 10).andExpect(status().isUnauthorized());
        send(without, "audio/mpeg", 10).andExpect(status().isForbidden());
        send(entitled, "application/zip", 10).andExpect(status().isUnsupportedMediaType());
        send(entitled, "audio/mpeg", 65).andExpect(status().isPayloadTooLarge());
        send(entitled, "audio/mpeg", 0).andExpect(status().isBadRequest());
        verifyNoInteractions(provider);
    }

    @Test
    @DisplayName("service en échec : 502, sans le détail du fournisseur")
    void providerFailure() throws Exception {
        when(provider.transcribeSegments(any(), any(), any()))
                .thenThrow(new TranscriptionProviderException("détail interne"));
        send(entitled, "audio/mpeg", 10).andExpect(status().isBadGateway())
                .andExpect(content().string(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("interne"))));
    }

    private ResultActions send(String token, String type, int size) throws Exception {
        return mockMvc.perform(post("/api/runner/transcription").contextPath("/api")
                .header("X-Runner-Token", token).contentType(type).content(new byte[size]));
    }

    private String token(boolean forge) {
        UUID userId = users.save(User.builder().email("stt-" + UUID.randomUUID() + "@example.com")
                .emailVerified(true).provider(AuthProvider.LOCAL).role(UserRole.USER).build()).getId();
        if (forge) {
            subscriptions.save(Subscription.builder().userId(userId).planCode(PlanCode.GOLD)
                    .status(SubscriptionStatus.ACTIVE).build());
        }
        UUID hostId = hosts.save(RunnerHost.builder().userId(userId).name("Poste").build()).getId();
        return tokens.issue(userId, hostId, "poste").clearToken();
    }
}
