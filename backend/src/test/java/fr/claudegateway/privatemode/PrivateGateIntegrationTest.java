package fr.claudegateway.privatemode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.jayway.jsonpath.JsonPath;

import fr.claudegateway.auth.JwtService;
import fr.claudegateway.user.AuthProvider;
import fr.claudegateway.user.User;
import fr.claudegateway.user.UserRepository;
import fr.claudegateway.user.UserRole;
import jakarta.servlet.http.Cookie;

/**
 * F-289 / SF-289-02 — la garde du mode privé de bout en bout. Les requêtes « d'Internet » portent
 * {@code X-Forwarded-For} (l'ingress le pose toujours) ; sans lui, c'est du trafic interne au cluster.
 *
 * <p>GARDE CI : toute réponse rendue à un visiteur sans badge est comparée, octet pour octet, à la 404 de nginx, et
 * passée au crible des mots qui nommeraient l'application. Ce test échoue si une route nouvelle ou une exemption trop
 * large laisse fuir le nom ou la description. La base H2 est partagée entre contextes : le mode est TOUJOURS
 * désactivé après chaque test.</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PrivateGateIntegrationTest {

    private static final String INTERNET = "203.0.113.7";
    private static final List<String> FORBIDDEN_WORDS =
            List.of("ng portal", "claude", "passerelle", "og:", "<script", "manifest", "favicon", "error", "{");

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private ApprovedDeviceRepository deviceRepository;
    @Autowired private UnbadgedSightingRepository sightingRepository;
    @Autowired private PrivateModeSettingsRepository settingsRepository;
    @Autowired private PrivateModeService modeService;
    @Autowired private JwtService jwtService;

    private User admin;
    private String adminToken;
    private String userToken;

    @BeforeEach
    void setUp() {
        cleanUp();
        admin = userRepository.save(User.builder().email("admin-" + UUID.randomUUID() + "@example.com")
                .emailVerified(true).provider(AuthProvider.LOCAL).role(UserRole.ADMIN).build());
        adminToken = jwtService.generateToken(admin);
        User user = userRepository.save(User.builder().email("user-" + UUID.randomUUID() + "@example.com")
                .emailVerified(true).provider(AuthProvider.LOCAL).role(UserRole.USER).build());
        userToken = jwtService.generateToken(user);
    }

    @AfterEach
    void cleanUp() {
        settingsRepository.deleteAll();
        sightingRepository.deleteAll();
        deviceRepository.deleteAll();
        modeService.invalidateCache();
    }

    private void enable() {
        settingsRepository.save(PrivateModeSettings.builder().id(PrivateModeSettings.SINGLETON_ID).enabled(true)
                .updatedAt(OffsetDateTime.now()).build());
        modeService.invalidateCache();
    }

    private static MockHttpServletRequestBuilder internet(MockHttpServletRequestBuilder request) {
        return request.contextPath("/api").header("X-Forwarded-For", INTERNET);
    }

    /** La réponse est la 404 neutre, et rien d'autre. */
    private static void assertNeutral(MvcResult result) throws Exception {
        MockHttpServletResponse response = result.getResponse();
        assertThat(response.getStatus()).isEqualTo(404);
        assertThat(response.getContentAsString()).isEqualTo(NeutralNotFound.BODY);
        assertThat(response.getContentType()).isEqualTo("text/html");
        assertThat(response.getHeaderNames()).containsExactlyInAnyOrder("Content-Type", "Content-Length");
        String lower = response.getContentAsString().toLowerCase(Locale.ROOT);
        assertThat(FORBIDDEN_WORDS).noneMatch(lower::contains);
    }

    private Cookie badgeFor(String token) throws Exception {
        String header = mockMvc.perform(internet(post("/api/devices/badge"))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andReturn().getResponse().getHeader(HttpHeaders.SET_COOKIE);
        return new Cookie(DeviceBadges.COOKIE_NAME,
                header.substring(DeviceBadges.COOKIE_NAME.length() + 1, header.indexOf(';')));
    }

    @Test
    @DisplayName("Mode désactivé (défaut) : rien ne change")
    void disabledChangesNothing() throws Exception {
        mockMvc.perform(internet(get("/api/hello"))).andExpect(status().isOk());
        mockMvc.perform(internet(get("/api/devices"))).andExpect(status().isUnauthorized());
        mockMvc.perform(internet(get("/api/private-gate/check"))).andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("Mode actif sans badge : route publique, connexion, route inconnue, santé vue d'Internet → la même 404 neutre")
    void unbadgedVisitorLearnsNothing() throws Exception {
        enable();

        assertNeutral(mockMvc.perform(internet(get("/api/hello"))).andReturn());
        assertNeutral(mockMvc.perform(internet(post("/api/auth/login")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"a@b.c\",\"password\":\"x\"}")).andReturn());
        assertNeutral(mockMvc.perform(internet(get("/api/inexistant/route"))).andReturn());
        assertNeutral(mockMvc.perform(internet(get("/api/actuator/health"))).andReturn());
        assertNeutral(mockMvc.perform(internet(get("/api/private-gate/check"))).andReturn());
        assertNeutral(mockMvc.perform(internet(get("/api/p/whatever"))).andReturn());
        // Même avec une session valide : le badge s'ajoute DEVANT l'authentification.
        assertNeutral(mockMvc.perform(internet(get("/api/devices"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + userToken)).andReturn());
        // Un faux badge ne vaut rien.
        assertNeutral(mockMvc.perform(internet(get("/api/hello"))
                .cookie(new Cookie(DeviceBadges.COOKIE_NAME, "faux"))).andReturn());
    }

    @Test
    @DisplayName("Mode actif avec badge valide : tout répond normalement ; badge retiré → 404 neutre dès la requête suivante")
    void badgedDevicePassesUntilRevoked() throws Exception {
        Cookie badge = badgeFor(userToken);
        enable();

        mockMvc.perform(internet(get("/api/hello")).cookie(badge)).andExpect(status().isOk());
        mockMvc.perform(internet(get("/api/private-gate/check")).cookie(badge)).andExpect(status().isNoContent());
        String json = mockMvc.perform(internet(get("/api/devices")).cookie(badge)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userToken))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String id = JsonPath.<List<String>>read(json, "$[*].id").get(0);

        mockMvc.perform(internet(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/devices/" + id)).cookie(badge)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userToken))
                .andExpect(status().isNoContent());

        assertNeutral(mockMvc.perform(internet(get("/api/hello")).cookie(badge)).andReturn());
    }

    @Test
    @DisplayName("Exemption RUNNER : artefact public servi sans badge ; appel sans jeton → 404 neutre, jamais le JSON")
    void runnerExemption() throws Exception {
        enable();

        int formats = mockMvc.perform(internet(get("/api/runner/download/formats"))).andReturn().getResponse()
                .getStatus();
        assertThat(formats).isEqualTo(200);
        assertNeutral(mockMvc.perform(internet(post("/api/runner/poll")).contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andReturn());
        assertNeutral(mockMvc.perform(internet(post("/api/runner/pair")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"FAUX\"}")).andReturn());
        // Route du préfixe refusée par la chaîne runner (denyAll) : 404 neutre aussi.
        assertNeutral(mockMvc.perform(internet(get("/api/runner/inexistant"))).andReturn());
    }

    @Test
    @DisplayName("Exemption PAIEMENT : webhook Stripe mal signé → 404 neutre ; GET sur le webhook (non exempté) → 404 neutre")
    void paymentWebhookExemption() throws Exception {
        enable();

        assertNeutral(mockMvc.perform(internet(post("/api/webhook/stripe")).header("Stripe-Signature", "t=1,v1=faux")
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andReturn());
        assertNeutral(mockMvc.perform(internet(get("/api/webhook/stripe"))).andReturn());
    }

    @Test
    @DisplayName("Exemption MCP : métadonnées de ressource servies ; /mcp sans jeton → 404 neutre")
    void mcpExemption() throws Exception {
        enable();

        mockMvc.perform(internet(get("/api/.well-known/oauth-protected-resource"))).andExpect(status().isOk());
        assertNeutral(mockMvc.perform(internet(post("/api/mcp")).contentType(MediaType.APPLICATION_JSON)
                .content("{}")).andReturn());
    }

    @Test
    @DisplayName("Exemption RELAIS : /internal sans secret → 404 neutre")
    void relayExemption() throws Exception {
        enable();

        assertNeutral(mockMvc.perform(internet(post("/api/internal/relay/tool-call"))
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andReturn());
    }

    @Test
    @DisplayName("Trafic interne au cluster (sans en-tête de transfert) : sondes et service vocal passent")
    void clusterTrafficPasses() throws Exception {
        enable();

        // La santé répond elle-même (UP ou DOWN selon le contexte de test), jamais la garde.
        String health = mockMvc.perform(get("/api/actuator/health").contextPath("/api")).andReturn().getResponse()
                .getContentAsString();
        assertThat(health).contains("\"status\"").isNotEqualTo(NeutralNotFound.BODY);
        mockMvc.perform(get("/api/hello").contextPath("/api")).andExpect(status().isOk());
    }

    @Test
    @DisplayName("Activation : réservée à l'ADMIN ; l'appareil qui active est badgé dans la même réponse ; code montré une fois")
    void safeActivation() throws Exception {
        mockMvc.perform(internet(post("/api/admin/private-mode/activate"))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userToken))
                .andExpect(status().isForbidden());
        assertThat(modeService.isActive()).isFalse();

        MvcResult result = mockMvc.perform(internet(post("/api/admin/private-mode/activate"))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recoveryUrl").value(org.hamcrest.Matchers.containsString("/api/devices/recover/")))
                .andReturn();

        assertThat(modeService.isActive()).isTrue();
        String code = JsonPath.read(result.getResponse().getContentAsString(), "$.recoveryCode");
        PrivateModeSettings settings = settingsRepository.findById(PrivateModeSettings.SINGLETON_ID).orElseThrow();
        assertThat(settings.getRecoveryCodeHash()).isNotNull().doesNotContain(code)
                .isEqualTo(DeviceBadges.sha256(code.replace("-", "")));
        String header = result.getResponse().getHeader(HttpHeaders.SET_COOKIE);
        assertThat(header).startsWith(DeviceBadges.COOKIE_NAME + "=");
        Cookie badge = new Cookie(DeviceBadges.COOKIE_NAME,
                header.substring(DeviceBadges.COOKIE_NAME.length() + 1, header.indexOf(';')));
        assertThat(deviceRepository.findByBadgeHash(DeviceBadges.sha256(badge.getValue())).orElseThrow().getOrigin())
                .isEqualTo(DeviceOrigin.ACTIVATION);

        // L'ADMIN n'est pas enfermé dehors : avec le badge reçu dans le geste, il continue.
        mockMvc.perform(internet(get("/api/admin/private-mode")).cookie(badge)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.currentDeviceBadged").value(true))
                .andExpect(jsonPath("$.recoveryCode").doesNotExist());
        assertThat(modeService.matchesRecoveryCode(code)).isTrue();

        mockMvc.perform(internet(post("/api/admin/private-mode/deactivate")).cookie(badge)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false));
        assertThat(modeService.matchesRecoveryCode(code)).isFalse();
        mockMvc.perform(internet(get("/api/hello"))).andExpect(status().isOk());
    }

    @Test
    @DisplayName("L'écran d'activation avertit des appareils vus sans badge (du compte appelant seulement)")
    void activationScreenWarnsAboutUnbadgedDevices() throws Exception {
        Cookie badge = badgeFor(adminToken);
        mockMvc.perform(internet(get("/api/devices")).header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                .header(HttpHeaders.USER_AGENT, "Mozilla/5.0 (Linux; Android 14; Pixel 8) Chrome/131.0 Mobile Safari/537.36"));
        mockMvc.perform(internet(get("/api/devices")).header(HttpHeaders.AUTHORIZATION, "Bearer " + userToken)
                .header(HttpHeaders.USER_AGENT, "Mozilla/5.0 (X11; Linux x86_64; rv:133.0) Firefox/133.0"));

        mockMvc.perform(internet(get("/api/admin/private-mode")).cookie(badge)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false))
                .andExpect(jsonPath("$.devices.length()").value(1))
                .andExpect(jsonPath("$.sightings.length()").value(1))
                .andExpect(jsonPath("$.sightings[0].label").value("Chrome · Android"));
    }
}
