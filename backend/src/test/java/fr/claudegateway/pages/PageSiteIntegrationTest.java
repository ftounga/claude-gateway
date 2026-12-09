package fr.claudegateway.pages;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import fr.claudegateway.auth.JwtService;
import fr.claudegateway.privatemode.ApprovedDeviceRepository;
import fr.claudegateway.privatemode.DeviceBadges;
import fr.claudegateway.privatemode.NeutralNotFound;
import fr.claudegateway.privatemode.PrivateModeService;
import fr.claudegateway.privatemode.PrivateModeSettings;
import fr.claudegateway.privatemode.PrivateModeSettingsRepository;
import fr.claudegateway.privatemode.UnbadgedSightingRepository;
import fr.claudegateway.user.AuthProvider;
import fr.claudegateway.user.User;
import fr.claudegateway.user.UserRepository;
import fr.claudegateway.user.UserRole;
import jakarta.servlet.http.Cookie;

/**
 * <b>Un site servi comme une page</b> (F-290 / SF-290-01) : 43 pages liées, publiées en une version, servies sous le
 * ticket de l'écran ; chaque lien relatif mène à une page servie, chaque ancre existe ; le routeur n'est posé que
 * dans un site ; la garde du mode privé (F-289) couvre les pages sœurs.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class PageSiteIntegrationTest {

    private static final String INTERNET = "203.0.113.9";

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private PageRepository pageRepository;
    @Autowired private PageService pageService;
    @Autowired private PageViewTicketService tickets;
    @Autowired private JwtService jwtService;
    @Autowired private PrivateModeSettingsRepository settingsRepository;
    @Autowired private UnbadgedSightingRepository sightingRepository;
    @Autowired private ApprovedDeviceRepository deviceRepository;
    @Autowired private PrivateModeService modeService;

    private User alice;
    private UUID bob;

    @BeforeEach
    void setUp() {
        cleanUpPrivateMode();
        pageRepository.deleteAll();
        alice = seedUser("alice-site@example.com");
        bob = seedUser("bob-site@example.com").getId();
    }

    @AfterEach
    void cleanUpPrivateMode() {
        settingsRepository.deleteAll();
        sightingRepository.deleteAll();
        deviceRepository.deleteAll();
        modeService.invalidateCache();
    }

    private User seedUser(String email) {
        return userRepository.findByEmail(email).orElseGet(() -> userRepository.save(User.builder().email(email)
                .emailVerified(true).provider(AuthProvider.LOCAL).role(UserRole.USER).build()));
    }

    private UUID publishSite(UUID userId, UUID pageId) {
        return pageService.publish(new PagePlace(userId, PageSpace.FORGE, UUID.randomUUID(), null), pageId,
                "Audit AWS", null, SiteFixture.dashboard(), SiteFixture.sisters()).page().getId();
    }

    private MockHttpServletResponse fetch(String ticket, String file) throws Exception {
        return mockMvc.perform(get("/api/p/" + ticket + "/" + file).contextPath("/api")).andReturn().getResponse();
    }

    @Test
    @DisplayName("CA1/CA2 — 43 pages : chaque lien relatif ouvre une page servie, chaque ancre existe ; le lien cassé rend la 404 neutre")
    void everyRelativeLinkOpensItsTarget() throws Exception {
        UUID page = publishSite(alice.getId(), null);
        String ticket = tickets.issue(alice.getId(), page, 0);

        Map<String, String> served = new HashMap<>();
        served.put("", fetch(ticket, "").getContentAsString(StandardCharsets.UTF_8));
        for (String name : SiteFixture.sisters().keySet()) {
            if (!name.endsWith(".html")) {
                continue;
            }
            MockHttpServletResponse response = fetch(ticket, name);
            assertThat(response.getStatus()).as(name).isEqualTo(200);
            assertThat(response.getContentType()).isEqualTo("text/html; charset=utf-8");
            assertThat(response.getHeader("Content-Security-Policy")).isEqualTo(PageContentPolicy.CSP);
            assertThat(response.getHeader("X-Content-Type-Options")).isEqualTo("nosniff");
            served.put(name, response.getContentAsString(StandardCharsets.UTF_8));
        }
        assertThat(served).hasSize(SiteFixture.PAGES + 1);

        int checked = 0;
        for (Map.Entry<String, String> source : served.entrySet()) {
            for (String href : SiteFixture.hrefs(source.getValue())) {
                if (!href.contains(".html") && !href.startsWith("#")) {
                    continue;
                }
                String target = href.startsWith("#") ? source.getKey()
                        : href.replaceFirst("^\\./", "").replaceFirst("#.*$", "");
                String anchor = href.contains("#") ? href.substring(href.indexOf('#') + 1) : null;
                if (target.equals(SiteFixture.BROKEN)) {
                    MockHttpServletResponse missing = fetch(ticket, target);
                    assertThat(missing.getStatus()).isEqualTo(404);
                    assertThat(missing.getHeader("Content-Security-Policy")).isEqualTo(PageContentPolicy.CSP);
                    continue;
                }
                String body = served.get(target);
                assertThat(body).as(source.getKey() + " → " + href).isNotNull();
                if (anchor != null) {
                    assertThat(body).as(source.getKey() + " → " + href).contains("id=\"" + anchor + "\"");
                }
                checked++;
            }
        }
        // findings.html est la cible la plus référencée, comme dans l'audit.
        assertThat(checked).isGreaterThan(300);
    }

    @Test
    @DisplayName("CA1/CA3/CA5 — page sœur : routeur posé, images en data:, Mermaid rendu ; index.html sert l'entrée")
    void sisterPagesAreRenderedLikeTheEntry() throws Exception {
        UUID page = publishSite(alice.getId(), null);
        String ticket = tickets.issue(alice.getId(), page, 0);

        String entry = fetch(ticket, "").getContentAsString(StandardCharsets.UTF_8);
        String account = fetch(ticket, SiteFixture.account(7)).getContentAsString(StandardCharsets.UTF_8);
        String policy = fetch(ticket, "policy.html").getContentAsString(StandardCharsets.UTF_8);
        String index = fetch(ticket, "index.html").getContentAsString(StandardCharsets.UTF_8);

        assertThat(entry).contains(PageSiteRouter.MARKER).contains("Audit AWS — campagne du 08/12");
        assertThat(account).contains(PageSiteRouter.MARKER).contains("src=\"data:image/png;base64,");
        assertThat(policy).contains(PageMermaidRuntime.SCRIPT_URL);
        assertThat(index).isEqualTo(entry);
        // La feuille de style reste une pièce jointe ordinaire, sans routeur.
        MockHttpServletResponse css = fetch(ticket, "style.css");
        assertThat(css.getContentType()).isEqualTo("text/css; charset=utf-8");
        assertThat(css.getContentAsString()).doesNotContain(PageSiteRouter.MARKER);
    }

    @Test
    @DisplayName("CA4 — non-régression : une page simple est servie exactement comme stockée, sans routeur")
    void singlePageUnchanged() throws Exception {
        String html = "<!doctype html><html><body><h1>Seule</h1><a href=\"autre.html\">x</a></body></html>";
        UUID page = pageService.publish(new PagePlace(alice.getId(), PageSpace.FORGE, UUID.randomUUID(), null), null,
                "Seule", null, html, Map.of("data.json", "{}".getBytes())).page().getId();
        String ticket = tickets.issue(alice.getId(), page, 0);

        assertThat(fetch(ticket, "").getContentAsString(StandardCharsets.UTF_8)).isEqualTo(html);
        assertThat(fetch(ticket, "autre.html").getStatus()).isEqualTo(404);
    }

    @Test
    @DisplayName("CA5/CA6 — index.html réservé ; un site de 200 fichiers passe, 201 non ; une page simple garde 20 pièces jointes")
    void limits() {
        PagePlace place = new PagePlace(alice.getId(), PageSpace.FORGE, UUID.randomUUID(), null);
        assertThatThrownBy(() -> pageService.publish(place, null, "Site", null, "<p>x</p>",
                Map.of("index.html", "<p>y</p>".getBytes()))).isInstanceOf(PageRejectedException.class)
                .hasMessageContaining("réservé au point d'entrée");

        Map<String, byte[]> files = new LinkedHashMap<>();
        for (int i = 1; i <= 199; i++) {
            files.put("p" + i + ".html", "<p>p</p>".getBytes());
        }
        assertThat(pageService.publish(place, null, "Site", null, "<p>x</p>", files).version()
                .getAttachmentCount()).isEqualTo(199);
        files.put("p200.html", "<p>p</p>".getBytes());
        assertThatThrownBy(() -> pageService.publish(place, null, "Site", null, "<p>x</p>", files))
                .isInstanceOf(PageRejectedException.class).hasMessageContaining("Site trop grand : 200 fichiers");

        Map<String, byte[]> plain = new LinkedHashMap<>();
        for (int i = 1; i <= 21; i++) {
            plain.put("f" + i + ".css", "a{}".getBytes());
        }
        assertThatThrownBy(() -> pageService.publish(place, null, "Simple", null, "<p>x</p>", plain))
                .isInstanceOf(PageRejectedException.class).hasMessageContaining("Trop de pièces jointes : 20");
    }

    @Test
    @DisplayName("CA7 — republier le dossier crée la v2 ; le ticket de la v1 sert la v1, le ticket courant la v2")
    void republishIsANewVersion() throws Exception {
        UUID page = publishSite(alice.getId(), null);
        Map<String, byte[]> next = new LinkedHashMap<>(SiteFixture.sisters());
        next.put("findings.html", "<!doctype html><html><body><h1>Constats campagne 2</h1></body></html>"
                .getBytes(StandardCharsets.UTF_8));
        int version = pageService.publish(new PagePlace(alice.getId(), PageSpace.FORGE, UUID.randomUUID(), null),
                page, "Audit AWS", null, SiteFixture.dashboard(), next).version().getVersion();
        assertThat(version).isEqualTo(2);

        assertThat(fetch(tickets.issue(alice.getId(), page, 1), "findings.html").getContentAsString(
                StandardCharsets.UTF_8)).contains("<h1>Constats</h1>");
        assertThat(fetch(tickets.issue(alice.getId(), page, 0), "findings.html").getContentAsString(
                StandardCharsets.UTF_8)).contains("Constats campagne 2");
    }

    @Test
    @DisplayName("CA8 — isolation : un ticket d'Alice n'ouvre aucune page sœur du site de Bob")
    void isolation() throws Exception {
        UUID bobSite = publishSite(bob, null);
        String aliceOnBob = tickets.issue(alice.getId(), bobSite, 0);

        assertThat(fetch(aliceOnBob, "findings.html").getStatus()).isEqualTo(404);
        assertThat(fetch(aliceOnBob, "index.html").getStatus()).isEqualTo(404);
        assertThat(pageService.attachment(alice.getId(), bobSite, null, "findings.html")).isEmpty();
    }

    @Test
    @DisplayName("CA9 — mode privé actif : page sœur sans badge → 404 neutre F-289 ; avec badge → servie")
    void privateModeGuardsSisterPages() throws Exception {
        UUID page = publishSite(alice.getId(), null);
        String ticket = tickets.issue(alice.getId(), page, 0);
        Cookie badge = badgeFor(jwtService.generateToken(alice));
        settingsRepository.save(PrivateModeSettings.builder().id(PrivateModeSettings.SINGLETON_ID).enabled(true)
                .updatedAt(OffsetDateTime.now()).build());
        modeService.invalidateCache();

        for (String file : new String[] { "findings.html", "index.html", "", SiteFixture.BROKEN }) {
            MockHttpServletResponse denied = mockMvc.perform(internet(get("/api/p/" + ticket + "/" + file)))
                    .andReturn().getResponse();
            assertThat(denied.getStatus()).isEqualTo(404);
            assertThat(denied.getContentAsString()).isEqualTo(NeutralNotFound.BODY);
        }
        mockMvc.perform(internet(get("/api/p/" + ticket + "/findings.html")).cookie(badge))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Security-Policy", PageContentPolicy.CSP));
    }

    private static MockHttpServletRequestBuilder internet(MockHttpServletRequestBuilder request) {
        return request.contextPath("/api").header("X-Forwarded-For", INTERNET);
    }

    private Cookie badgeFor(String token) throws Exception {
        String header = mockMvc.perform(internet(post("/api/devices/badge"))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andReturn().getResponse().getHeader(HttpHeaders.SET_COOKIE);
        return new Cookie(DeviceBadges.COOKIE_NAME,
                header.substring(DeviceBadges.COOKIE_NAME.length() + 1, header.indexOf(';')));
    }
}
