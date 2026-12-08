package fr.claudegateway.privatemode;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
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
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import com.jayway.jsonpath.JsonPath;

import fr.claudegateway.account.AccountService;
import fr.claudegateway.auth.JwtService;
import fr.claudegateway.user.AuthProvider;
import fr.claudegateway.user.User;
import fr.claudegateway.user.UserRepository;
import fr.claudegateway.user.UserRole;
import jakarta.servlet.http.Cookie;

/**
 * F-289 / SF-289-01 — le badge d'appareil de bout en bout : pré-badgeage par une session, jamais pour un anonyme ;
 * reconduction ; liste, renommage, retrait isolés par compte ; appareils vus sans badge ; purge du compte.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class DeviceApiIntegrationTest {

    private static final String CHROME_WINDOWS =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36";
    private static final String FIREFOX_LINUX = "Mozilla/5.0 (X11; Linux x86_64; rv:133.0) Gecko/20100101 Firefox/133.0";

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private ApprovedDeviceRepository deviceRepository;
    @Autowired private UnbadgedSightingRepository sightingRepository;
    @Autowired private JwtService jwtService;
    @Autowired private AccountService accountService;

    private User alice;
    private String aliceToken;
    private User bob;
    private String bobToken;

    @BeforeEach
    void setUp() {
        sightingRepository.deleteAll();
        deviceRepository.deleteAll();
        alice = userRepository.save(User.builder().email("alice-" + UUID.randomUUID() + "@example.com")
                .emailVerified(true).provider(AuthProvider.LOCAL).role(UserRole.USER).build());
        aliceToken = jwtService.generateToken(alice);
        bob = userRepository.save(User.builder().email("bob-" + UUID.randomUUID() + "@example.com")
                .emailVerified(true).provider(AuthProvider.LOCAL).role(UserRole.USER).build());
        bobToken = jwtService.generateToken(bob);
    }

    private MvcResult badge(String token, Cookie cookie, String userAgent) throws Exception {
        var request = post("/api/devices/badge").contextPath("/api")
                .header(HttpHeaders.USER_AGENT, userAgent)
                .header("X-Forwarded-For", "203.0.113.7");
        if (token != null) {
            request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        if (cookie != null) {
            request.cookie(cookie);
        }
        return mockMvc.perform(request).andReturn();
    }

    private static Cookie badgeCookie(MvcResult result) {
        String header = result.getResponse().getHeader(HttpHeaders.SET_COOKIE);
        assertThat(header).startsWith(DeviceBadges.COOKIE_NAME + "=");
        String value = header.substring(DeviceBadges.COOKIE_NAME.length() + 1, header.indexOf(';'));
        return new Cookie(DeviceBadges.COOKIE_NAME, value);
    }

    @Test
    @DisplayName("Une session sans badge reçoit un cookie __Host- HttpOnly/Secure/Lax d'un an ; seule l'empreinte est en base")
    void sessionGetsBadge() throws Exception {
        MvcResult result = badge(aliceToken, null, CHROME_WINDOWS);

        assertThat(result.getResponse().getStatus()).isEqualTo(200);
        String header = result.getResponse().getHeader(HttpHeaders.SET_COOKIE);
        assertThat(header).contains("Path=/").contains("Max-Age=31536000").contains("Secure").contains("HttpOnly")
                .contains("SameSite=Lax").doesNotContain("Domain");
        Cookie cookie = badgeCookie(result);
        ApprovedDevice device = deviceRepository.findByBadgeHash(DeviceBadges.sha256(cookie.getValue())).orElseThrow();
        assertThat(device.getUserId()).isEqualTo(alice.getId());
        assertThat(device.getLabel()).isEqualTo("Chrome · Windows");
        assertThat(device.getOrigin()).isEqualTo(DeviceOrigin.PREBADGE);
        assertThat(deviceRepository.findAll()).noneMatch(d -> d.getBadgeHash().equals(cookie.getValue()));
        assertThat(JsonPath.<Boolean>read(result.getResponse().getContentAsString(), "$.created")).isTrue();
    }

    @Test
    @DisplayName("Un visiteur anonyme ne reçoit ni badge ni appareil (401)")
    void anonymousGetsNothing() throws Exception {
        MvcResult result = badge(null, null, CHROME_WINDOWS);

        assertThat(result.getResponse().getStatus()).isEqualTo(401);
        assertThat(result.getResponse().getHeader(HttpHeaders.SET_COOKIE)).isNull();
        assertThat(deviceRepository.count()).isZero();
    }

    @Test
    @DisplayName("Le badge présenté est reconduit : aucun nouvel appareil, cookie reposé")
    void badgeIsRenewed() throws Exception {
        Cookie cookie = badgeCookie(badge(aliceToken, null, CHROME_WINDOWS));

        MvcResult second = badge(aliceToken, cookie, CHROME_WINDOWS);

        assertThat(JsonPath.<Boolean>read(second.getResponse().getContentAsString(), "$.created")).isFalse();
        assertThat(badgeCookie(second).getValue()).isEqualTo(cookie.getValue());
        assertThat(deviceRepository.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("Le badge d'un autre compte n'est pas repris : un nouvel appareil est créé pour l'appelant")
    void foreignBadgeIsNotReused() throws Exception {
        Cookie aliceCookie = badgeCookie(badge(aliceToken, null, CHROME_WINDOWS));

        MvcResult result = badge(bobToken, aliceCookie, CHROME_WINDOWS);

        assertThat(badgeCookie(result).getValue()).isNotEqualTo(aliceCookie.getValue());
        assertThat(deviceRepository.findByUserIdAndRevokedAtIsNullOrderByLastSeenAtDesc(bob.getId())).hasSize(1);
    }

    @Test
    @DisplayName("La liste ne montre que les appareils du compte ; « current » désigne celui de la requête")
    void listIsIsolatedAndMarksCurrent() throws Exception {
        Cookie chrome = badgeCookie(badge(aliceToken, null, CHROME_WINDOWS));
        badgeCookie(badge(aliceToken, null, FIREFOX_LINUX));
        badgeCookie(badge(bobToken, null, CHROME_WINDOWS));

        String json = mockMvc.perform(get("/api/devices").contextPath("/api")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken).cookie(chrome))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        List<String> labels = JsonPath.read(json, "$[*].label");
        assertThat(labels).containsExactlyInAnyOrder("Chrome · Windows", "Firefox · Linux");
        List<Boolean> current = JsonPath.read(json, "$[?(@.label == 'Chrome · Windows')].current");
        assertThat(current).containsExactly(true);
        assertThat(json).doesNotContain("badgeHash");
    }

    @Test
    @DisplayName("Renommer et retirer l'appareil d'un autre compte : 404, l'appareil reste valide")
    void foreignDeviceIsUntouchable() throws Exception {
        badge(bobToken, null, CHROME_WINDOWS);
        UUID bobDevice = deviceRepository.findByUserIdAndRevokedAtIsNullOrderByLastSeenAtDesc(bob.getId()).get(0).getId();

        mockMvc.perform(delete("/api/devices/" + bobDevice).contextPath("/api")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(patch("/api/devices/" + bobDevice).contextPath("/api")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"label\":\"volé\"}"))
                .andExpect(status().isNotFound());

        ApprovedDevice untouched = deviceRepository.findById(bobDevice).orElseThrow();
        assertThat(untouched.isActive()).isTrue();
        assertThat(untouched.getLabel()).isEqualTo("Chrome · Windows");
    }

    @Test
    @DisplayName("Renommer son appareil ; un libellé vide est refusé (400)")
    void renameOwnDevice() throws Exception {
        Cookie cookie = badgeCookie(badge(aliceToken, null, CHROME_WINDOWS));
        UUID id = deviceRepository.findByBadgeHash(DeviceBadges.sha256(cookie.getValue())).orElseThrow().getId();

        mockMvc.perform(patch("/api/devices/" + id).contextPath("/api")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"label\":\"  PC maison \"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.label").value("PC maison"));
        mockMvc.perform(patch("/api/devices/" + id).contextPath("/api")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"label\":\"  \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_label"));
    }

    @Test
    @DisplayName("Retirer son appareil : son badge n'est plus reconnu, il disparaît de la liste")
    void revokeOwnDevice() throws Exception {
        Cookie cookie = badgeCookie(badge(aliceToken, null, CHROME_WINDOWS));
        UUID id = deviceRepository.findByBadgeHash(DeviceBadges.sha256(cookie.getValue())).orElseThrow().getId();

        mockMvc.perform(delete("/api/devices/" + id).contextPath("/api")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken))
                .andExpect(status().isNoContent());

        assertThat(deviceRepository.findById(id).orElseThrow().isActive()).isFalse();
        mockMvc.perform(get("/api/devices").contextPath("/api")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken))
                .andExpect(jsonPath("$.length()").value(0));
        // Le badge retiré, présenté à nouveau, ne revit pas : un nouvel appareil est créé.
        MvcResult again = badge(aliceToken, cookie, CHROME_WINDOWS);
        assertThat(badgeCookie(again).getValue()).isNotEqualTo(cookie.getValue());
    }

    @Test
    @DisplayName("Une requête authentifiée sans badge est notée « vue sans badge » ; le badgeage du même navigateur l'efface")
    void unbadgedSightingIsRecordedThenCleared() throws Exception {
        mockMvc.perform(get("/api/devices").contextPath("/api")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken)
                        .header(HttpHeaders.USER_AGENT, FIREFOX_LINUX)
                        .header("X-Forwarded-For", "203.0.113.7"))
                .andExpect(status().isOk());
        assertThat(sightingRepository.findAll()).singleElement()
                .satisfies(s -> {
                    assertThat(s.getUserId()).isEqualTo(alice.getId());
                    assertThat(s.getUserAgent()).isEqualTo(FIREFOX_LINUX);
                });

        badge(aliceToken, null, FIREFOX_LINUX);

        assertThat(sightingRepository.count()).isZero();
    }

    @Test
    @DisplayName("Un appel venu du cluster (sans en-tête de transfert) n'est jamais noté")
    void clusterCallIsNotASighting() throws Exception {
        mockMvc.perform(get("/api/devices").contextPath("/api")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken)
                        .header(HttpHeaders.USER_AGENT, "python-httpx/0.27"))
                .andExpect(status().isOk());

        assertThat(sightingRepository.count()).isZero();
    }

    @Test
    @DisplayName("La suppression du compte efface ses appareils et ses notes, pas ceux des autres")
    void accountDeletionPurges() throws Exception {
        badge(aliceToken, null, CHROME_WINDOWS);
        badge(bobToken, null, CHROME_WINDOWS);
        mockMvc.perform(get("/api/devices").contextPath("/api")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken)
                .header(HttpHeaders.USER_AGENT, FIREFOX_LINUX)
                .header("X-Forwarded-For", "203.0.113.7"));

        accountService.deleteAccount(alice.getId());

        assertThat(deviceRepository.findAll()).extracting(ApprovedDevice::getUserId).containsOnly(bob.getId());
        assertThat(sightingRepository.findAll()).isEmpty();
    }

    @Test
    @DisplayName("Le badge part avec l'en-tête Set-Cookie seulement sur le badgeage, jamais sur la liste")
    void listDoesNotSetCookie() throws Exception {
        mockMvc.perform(get("/api/devices").contextPath("/api")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken))
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
    }
}
