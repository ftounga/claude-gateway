package fr.claudegateway.pages;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.ActiveProfiles;

import com.fasterxml.jackson.databind.ObjectMapper;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceExecutionTarget;
import fr.claudegateway.runner.audit.RunnerAuditService;
import fr.claudegateway.runner.channel.RunnerCallResult;
import fr.claudegateway.runner.channel.RunnerTarget;
import fr.claudegateway.runner.exec.RunnerToolGateway;
import fr.claudegateway.user.AuthProvider;
import fr.claudegateway.user.User;
import fr.claudegateway.user.UserRepository;
import fr.claudegateway.user.UserRole;

/**
 * <b>Le critère du PO, de bout en bout</b> (F-291 / SF-291-02) : le dossier d'audit (43 pages) est publié par l'outil
 * en un appel, puis republié pour la campagne suivante ; chaque page sœur est servie, chaque lien relatif mène à une
 * page rangée. Le runner est simulé ; rangement, stockage et service sont réels.
 */
@SpringBootTest
@ActiveProfiles("test")
class PageToolSiteIntegrationTest {

    private static final String DIR = "security-assessment/reports";

    @Autowired private PageToolExecutor executor;
    @Autowired private PageService pageService;
    @Autowired private PageRepository pageRepository;
    @Autowired private UserRepository userRepository;

    @MockBean private RunnerToolGateway runner;
    @MockBean private RunnerAuditService audit;

    private final ObjectMapper mapper = new ObjectMapper();
    private UUID alice;
    private Workspace workspace;

    @BeforeEach
    void setUp() {
        pageRepository.deleteAll();
        alice = userRepository.findByEmail("alice-page-site-tool@example.com").map(User::getId)
                .orElseGet(() -> userRepository.save(User.builder().email("alice-page-site-tool@example.com")
                        .emailVerified(true).provider(AuthProvider.LOCAL).role(UserRole.USER).build()).getId());
        workspace = new Workspace();
        workspace.setId(UUID.randomUUID());
        workspace.setUserId(alice);
        workspace.setHostId(UUID.randomUUID());
        workspace.setProjectPath("");
        workspace.setExecutionTarget(WorkspaceExecutionTarget.RUNNER);
        RunnerTarget target = new RunnerTarget(workspace.getHostId(), workspace.getId(), "");
        Map<String, byte[]> files = SiteFixture.sisters();
        List<String> lines = new ArrayList<>();
        files.forEach((name, bytes) -> {
            lines.add(DIR + "/" + name);
            if (name.endsWith(".png")) {
                when(runner.readFileBytes(eq(target), anyString(), eq(DIR + "/" + name), anyLong(), anyInt()))
                        .thenReturn(new RunnerCallResult(true, Base64.getEncoder().encodeToString(bytes), false, null,
                                1L, (long) bytes.length, null, null, "", false));
            } else {
                String text = new String(bytes, StandardCharsets.UTF_8);
                when(runner.readFile(eq(target), anyString(), eq(DIR + "/" + name)))
                        .thenReturn(new RunnerCallResult(true, text, false, null, 1L, (long) bytes.length, null, null,
                                "", false));
            }
        });
        when(runner.glob(eq(target), anyString(), any())).thenReturn(new RunnerCallResult(true,
                String.join("\n", lines), false, null, 1L, null, null, null, "", false));
    }

    @Test
    @DisplayName("CA8 — l'audit publié par l'outil est servi ; ses liens mènent à des pages rangées ; republier = v2")
    void auditFolderIsPublishedServedAndRepublished() throws Exception {
        PageToolExecutor.Outcome first = executor.execute(alice, workspace, "c1",
                mapper.readTree("{\"title\":\"Audit AWS\",\"folder\":\"" + DIR + "\"}"));
        assertThat(first.error()).as(first.content()).isFalse();
        UUID pageId = first.published().page().getId();

        String entry = new String(pageService.servedEntry(alice, pageId, null).content(), StandardCharsets.UTF_8);
        assertThat(entry).contains("Audit AWS — campagne du 08/12").contains(PageSiteRouter.MARKER);
        int links = 0;
        for (String href : SiteFixture.hrefs(entry)) {
            String file = href.replaceFirst("#.*$", "");
            if (!file.endsWith(".html") || file.equals(SiteFixture.BROKEN)) {
                continue;
            }
            assertThat(pageService.attachment(alice, pageId, null, file)).as(href).isPresent();
            links++;
        }
        assertThat(links).isGreaterThan(80);
        assertThat(pageService.attachment(alice, pageId, null, "dashboard.html")).isPresent();

        PageToolExecutor.Outcome second = executor.execute(alice, workspace, "c2", mapper.readTree(
                "{\"title\":\"Audit AWS\",\"folder\":\"" + DIR + "\",\"page_id\":\"" + pageId + "\"}"));
        assertThat(second.error()).isFalse();
        assertThat(second.published().version().getVersion()).isEqualTo(2);
        assertThat(second.content()).contains("version 2").contains("43 pages");
    }
}
