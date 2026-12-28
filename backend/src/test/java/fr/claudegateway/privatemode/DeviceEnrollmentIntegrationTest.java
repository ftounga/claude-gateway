package fr.claudegateway.privatemode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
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
 * F-289 / SF-289-03 — ajouter un appareil, mode privé ACTIF, vu d'Internet ({@code X-Forwarded-For}) : lien à usage
 * unique, page d'approbation anonyme, badge du compte émetteur, secours par code. Le mode est désactivé après chaque
 * test (base H2 partagée entre contextes).
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DeviceEnrollmentIntegrationTest {

    private static final List<String> FORBIDDEN_WORDS = List.of("ng portal", "claude", "passerelle", "og:", "<script");

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private ApprovedDeviceRepository deviceRepository;
    @Autowired private UnbadgedSightingRepository sightingRepository;
    @Autowired private DeviceEnrollmentLinkRepository linkRepository;
    @Autowired private PrivateModeSettingsRepository settingsRepository;
    @Autowired private PrivateModeService modeService;
    @Autowired private JwtService jwtService;

    @Value("${app.frontend-url:http://localhost:4200}") private String frontendUrl;

    private User admin;
    private String adminToken;
    private User bob;
    private String bobToken;
    private Cookie adminBadge;
    private Cookie bobBadge;

    @BeforeEach
    void setUp() throws Exception {
        cleanUp();
        admin = userRepository.save(User.builder().email("admin-" + UUID.randomUUID() + "@example.com")
                .emailVerified(true).provider(AuthProvider.LOCAL).role(UserRole.ADMIN).build());
        adminToken = jwtService.generateToken(admin);
        bob = userRepository.save(User.builder().email("bob-" + UUID.randomUUID() + "@example.com")
                .emailVerified(true).provider(AuthProvider.LOCAL).role(UserRole.USER).build());
        bobToken = jwtService.generateToken(bob);
        bobBadge = cookieOf(mockMvc.perform(internet(post("/api/devices/badge"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + bobToken)).andReturn());
        // L'ADMIN active le mode depuis son appareil, badgé dans le même geste.
        MvcResult activation = mockMvc.perform(internet(post("/api/admin/private-mode/activate"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)).andExpect(status().isOk()).andReturn();
        adminBadge = cookieOf(activation);
        recoveryCode = JsonPath.read(activation.getResponse().getContentAsString(), "$.recoveryCode");
    }

    private String recoveryCode;

    @AfterEach
    void cleanUp() {
        settingsRepository.deleteAll();
        linkRepository.deleteAll();
        sightingRepository.deleteAll();
        deviceRepository.deleteAll();
        modeService.invalidateCache();
    }

    private static MockHttpServletRequestBuilder internet(MockHttpServletRequestBuilder request) {
        return request.contextPath("/api").header("X-Forwarded-For", "203.0.113.9");
    }

    private static Cookie cookieOf(MvcResult result) {
        String header = result.getResponse().getHeader(HttpHeaders.SET_COOKIE);
        assertThat(header).startsWith(DeviceBadges.COOKIE_NAME + "=");
        return new Cookie(DeviceBadges.COOKIE_NAME,
                header.substring(DeviceBadges.COOKIE_NAME.length() + 1, header.indexOf(';')));
    }

    private static void assertNeutral(MvcResult result) throws Exception {
        MockHttpServletResponse response = result.getResponse();
        assertThat(response.getStatus()).isEqualTo(404);
        assertThat(response.getContentAsString()).isEqualTo(NeutralNotFound.BODY);
        assertThat(response.getHeader(HttpHeaders.SET_COOKIE)).isNull();
    }

    /** Émet un lien depuis un appareil approuvé ; renvoie le chemin {@code /api/devices/enroll/<jeton>}. */
    private String issueLink(String token, Cookie badge) throws Exception {
        String json = mockMvc.perform(internet(post("/api/devices/enrollment-links")).cookie(badge)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String url = JsonPath.read(json, "$.url");
        return url.substring(url.indexOf("/api/devices/enroll/"));
    }

    @Test
    @DisplayName("Le lien émis : 10 minutes, QR SVG, jeton jamais stocké en clair")
    void linkIsIssued() throws Exception {
        String json = mockMvc.perform(internet(post("/api/devices/enrollment-links")).cookie(adminBadge)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        String url = JsonPath.read(json, "$.url");
        String token = url.substring(url.lastIndexOf('/') + 1);
        assertThat(url).contains("/api/devices/enroll/");
        assertThat(JsonPath.<String>read(json, "$.qrSvg")).startsWith("<svg");
        OffsetDateTime expiresAt = OffsetDateTime.parse(JsonPath.read(json, "$.expiresAt"));
        assertThat(Duration.between(OffsetDateTime.now(), expiresAt)).isBetween(Duration.ofMinutes(9),
                Duration.ofMinutes(10));
        assertThat(linkRepository.findAll()).singleElement()
                .satisfies(l -> assertThat(l.getTokenHash()).isEqualTo(DeviceBadges.sha256(token)).isNotEqualTo(token));
    }

    @Test
    @DisplayName("Émettre un lien exige une session (badgé mais sans JWT → 401)")
    void issuingNeedsSession() throws Exception {
        mockMvc.perform(internet(post("/api/devices/enrollment-links")).cookie(adminBadge))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("Nouvel appareil : la page s'affiche sans rien nommer, deux fois ; le POST badge l'appareil pour le compte émetteur")
    void newDeviceEnrolls() throws Exception {
        String path = issueLink(bobToken, bobBadge);

        for (int i = 0; i < 2; i++) {
            MockHttpServletResponse page = mockMvc.perform(internet(get(path))).andReturn().getResponse();
            assertThat(page.getStatus()).isEqualTo(200);
            assertThat(page.getContentType()).startsWith("text/html");
            assertThat(page.getHeader(HttpHeaders.CACHE_CONTROL)).isEqualTo("no-store");
            assertThat(page.getHeader(HttpHeaders.SET_COOKIE)).isNull();
            String lower = page.getContentAsString().toLowerCase(Locale.ROOT);
            assertThat(FORBIDDEN_WORDS).noneMatch(lower::contains);
            assertThat(lower).contains("approuver cet appareil");
        }

        MvcResult enrolled = mockMvc.perform(internet(post(path))).andReturn();
        assertThat(enrolled.getResponse().getStatus()).isEqualTo(303);
        assertThat(enrolled.getResponse().getHeader(HttpHeaders.LOCATION)).isEqualTo("/");
        Cookie newBadge = cookieOf(enrolled);
        ApprovedDevice device = deviceRepository.findByBadgeHash(DeviceBadges.sha256(newBadge.getValue())).orElseThrow();
        assertThat(device.getUserId()).isEqualTo(bob.getId());
        assertThat(device.getOrigin()).isEqualTo(DeviceOrigin.LINK);
        assertThat(linkRepository.findAll()).singleElement()
                .satisfies(l -> assertThat(l.getUsedDeviceId()).isEqualTo(device.getId()));

        // Le badge reçu ouvre l'application.
        mockMvc.perform(internet(get("/api/hello")).cookie(newBadge)).andExpect(status().isOk());
        // Le lien est usé : ni la page, ni un second badge.
        assertNeutral(mockMvc.perform(internet(get(path))).andReturn());
        assertNeutral(mockMvc.perform(internet(post(path))).andReturn());
        assertThat(deviceRepository.findByUserIdAndRevokedAtIsNullOrderByLastSeenAtDesc(bob.getId())).hasSize(2);
        assertThat(deviceRepository.findByUserIdAndRevokedAtIsNullOrderByLastSeenAtDesc(admin.getId())).hasSize(1);
    }

    @Test
    @DisplayName("Lien expiré, ou jeton inconnu : 404 neutre")
    void expiredOrUnknownLink() throws Exception {
        String path = issueLink(adminToken, adminBadge);
        DeviceEnrollmentLink link = linkRepository.findAll().get(0);
        link.setExpiresAt(OffsetDateTime.now().minusSeconds(1));
        linkRepository.save(link);

        assertNeutral(mockMvc.perform(internet(get(path))).andReturn());
        assertNeutral(mockMvc.perform(internet(post(path))).andReturn());
        assertNeutral(mockMvc.perform(internet(get("/api/devices/enroll/inconnu"))).andReturn());
        assertNeutral(mockMvc.perform(internet(get("/api/devices/enroll/" + "x".repeat(80)))).andReturn());
    }

    @Test
    @DisplayName("Code de secours : bon code → page puis badge du compte activateur ; faux code → 404 neutre")
    void recoveryCode() throws Exception {
        String path = "/api/devices/recover/" + recoveryCode;

        MockHttpServletResponse page = mockMvc.perform(internet(get(path))).andReturn().getResponse();
        assertThat(page.getStatus()).isEqualTo(200);
        assertThat(page.getContentAsString()).contains("Code de secours");

        MvcResult recovered = mockMvc.perform(internet(post(path))).andReturn();
        assertThat(recovered.getResponse().getStatus()).isEqualTo(303);
        ApprovedDevice device = deviceRepository.findByBadgeHash(DeviceBadges.sha256(cookieOf(recovered).getValue()))
                .orElseThrow();
        assertThat(device.getUserId()).isEqualTo(admin.getId());
        assertThat(device.getOrigin()).isEqualTo(DeviceOrigin.RECOVERY);

        // Recopié en minuscules sans tirets : toujours reconnu.
        assertThat(mockMvc.perform(internet(get("/api/devices/recover/" + recoveryCode.replace("-", "").toLowerCase())))
                .andReturn().getResponse().getStatus()).isEqualTo(200);
        assertNeutral(mockMvc.perform(internet(get("/api/devices/recover/AAAAA-BBBBB-CCCCC-DDDDD"))).andReturn());
        assertNeutral(mockMvc.perform(internet(post("/api/devices/recover/AAAAA-BBBBB-CCCCC-DDDDD"))).andReturn());
    }

    @Test
    @DisplayName("Mode désactivé : le code de secours ne vaut plus rien")
    void recoveryCodeDiesWithDeactivation() throws Exception {
        mockMvc.perform(internet(post("/api/admin/private-mode/deactivate")).cookie(adminBadge)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)).andExpect(status().isOk());

        MockHttpServletResponse response = mockMvc.perform(internet(get("/api/devices/recover/" + recoveryCode)))
                .andReturn().getResponse();
        assertThat(response.getStatus()).isEqualTo(404);
        assertThat(response.getContentAsString()).isEqualTo(NeutralNotFound.BODY);
    }

    @Test
    @DisplayName("SF-289-06 — le bouton passe comme dans un navigateur : page sans no-referrer, POST avec Origin")
    void approvalWorksWithBrowserOrigin() throws Exception {
        for (String path : List.of(issueLink(adminToken, adminBadge), "/api/devices/recover/" + recoveryCode)) {
            MockHttpServletResponse page = mockMvc.perform(internet(get(path))).andExpect(status().isOk())
                    .andReturn().getResponse();
            // no-referrer ferait envoyer « Origin: null » : 403 CORS, rendu en 404 neutre (constaté le 2026-12-28).
            assertThat(page.getHeader("Referrer-Policy")).isEqualTo("strict-origin");
            assertThat(page.getContentAsString()).contains("name=\"referrer\" content=\"strict-origin\"")
                    .doesNotContain("no-referrer");

            MvcResult approved = mockMvc.perform(internet(post(path)).header(HttpHeaders.ORIGIN, frontendUrl))
                    .andExpect(status().isSeeOther()).andReturn();
            assertThat(cookieOf(approved).getValue()).isNotBlank();
        }
    }

    @Test
    @DisplayName("SF-289-06 — une origine étrangère ou opaque reste refusée et ne consomme pas le lien")
    void foreignOriginIsStillRefused() throws Exception {
        String path = issueLink(adminToken, adminBadge);
        for (String origin : List.of("null", "https://exemple.invalid")) {
            assertNeutral(mockMvc.perform(internet(post(path)).header(HttpHeaders.ORIGIN, origin)).andReturn());
        }
        mockMvc.perform(internet(post(path)).header(HttpHeaders.ORIGIN, frontendUrl))
                .andExpect(status().isSeeOther());
    }
}
