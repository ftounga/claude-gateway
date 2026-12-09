package fr.claudegateway.privatemode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockHttpServletResponse;

import fr.claudegateway.privatemode.PrivateGateExemptions.Category;

/** F-289 / SF-289-02 — l'inventaire des exemptions, la 404 neutre et l'état du mode, sans contexte Spring. */
class PrivateGateExemptionsTest {

    @ParameterizedTest(name = "{0} {1} → {2}")
    @CsvSource({
            "POST,/runner/pair,RUNNER",
            "GET,/runner/ws,RUNNER",
            "POST,/runner/poll,RUNNER",
            "GET,/runner/update/manifest,RUNNER",
            "GET,/runner/download/formats,RUNNER",
            "POST,/runner/jarvis/session,RUNNER",
            "POST,/internal/relay/tool-call,RELAY",
            "POST,/webhook/stripe,PAYMENT_WEBHOOK",
            "POST,/mcp,MCP",
            "GET,/mcp,MCP",
            "POST,/oauth2/token,MCP",
            "GET,/oauth2/jwks,MCP",
            "POST,/connect/register,MCP",
            "GET,/.well-known/oauth-authorization-server,MCP",
            "GET,/.well-known/oauth-protected-resource,MCP",
            "GET,/devices/enroll/abc,BADGE_ISSUING",
            "POST,/devices/enroll/abc,BADGE_ISSUING",
            "GET,/devices/recover/ABCDE-FGHJK,BADGE_ISSUING"
    })
    void exempted(String method, String path, Category expected) {
        assertThat(PrivateGateExemptions.of(method, path)).contains(expected);
    }

    @ParameterizedTest(name = "{0} {1} exige un badge")
    @CsvSource({
            "GET,/hello",
            "POST,/auth/login",
            "GET,/actuator/health",
            "GET,/webhook/stripe",
            "GET,/oauth2/authorize",
            "GET,/oauth2/authorization/google",
            "GET,/login/oauth2/code/google",
            "GET,/p/xyz",
            "GET,/p/t1.abc.def/findings.html",
            "GET,/p/t1.abc.def/index.html",
            "GET,/pages/lib/mermaid.js",
            "GET,/devices",
            "POST,/devices/badge",
            "GET,/devices/enroll/a/b",
            "GET,/private-gate/check",
            "GET,/jarvis/calendar/oauth/callback",
            "GET,/runner;x=1/../hello",
            "GET,/runner/%2e%2e/hello",
            "GET,/runner/..//hello",
            "GET,/mcp/../admin"
    })
    void notExempted(String method, String path) {
        assertThat(PrivateGateExemptions.of(method, path)).isEmpty();
    }

    @Test
    @DisplayName("La 404 neutre : octets exacts de nginx, text/html, aucun autre en-tête, rien qui nomme l'application")
    void neutralNotFound() throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setContentType("application/json");

        NeutralNotFound.write(response);

        assertThat(response.getStatus()).isEqualTo(404);
        assertThat(response.getContentType()).isEqualTo("text/html");
        assertThat(response.getHeaderNames()).containsExactlyInAnyOrder("Content-Type", "Content-Length");
        assertThat(response.getContentAsString()).isEqualTo("<html>\r\n<head><title>404 Not Found</title></head>\r\n"
                + "<body>\r\n<center><h1>404 Not Found</h1></center>\r\n<hr><center>nginx</center>\r\n</body>\r\n"
                + "</html>\r\n");
        assertThat(response.getContentLength()).isEqualTo(NeutralNotFound.BODY.length());
    }

    @Test
    @DisplayName("Coupure d'urgence : le mode est inactif même activé en base")
    void forceOffWins() {
        PrivateModeSettingsRepository repository = mock(PrivateModeSettingsRepository.class);
        when(repository.findById(any())).thenReturn(Optional.of(PrivateModeSettings.builder()
                .id(1).enabled(true).build()));
        Clock clock = Clock.fixed(Instant.parse("2026-12-08T10:00:00Z"), ZoneOffset.UTC);

        PrivateModeService forced = new PrivateModeService(repository, mock(DeviceBadgeService.class),
                new PrivateModeProperties(true), clock, "https://portal.example");
        PrivateModeService normal = new PrivateModeService(repository, mock(DeviceBadgeService.class),
                new PrivateModeProperties(false), clock, "https://portal.example");

        assertThat(forced.isActive()).isFalse();
        assertThat(forced.isForcedOff()).isTrue();
        assertThat(normal.isActive()).isTrue();
    }

    @Test
    @DisplayName("Code de secours : 4 groupes de 5, alphabet sans ambiguïté ; recopié sans tirets ni casse, il reste le même")
    void recoveryCode() {
        String code = PrivateModeService.newRecoveryCode();
        assertThat(code).matches("[ABCDEFGHJKMNPQRSTVWXYZ2-9]{5}(-[ABCDEFGHJKMNPQRSTVWXYZ2-9]{5}){3}");
        assertThat(PrivateModeService.normalizeRecoveryCode(code.toLowerCase().replace("-", " ")))
                .isEqualTo(code.replace("-", ""));
    }
}
