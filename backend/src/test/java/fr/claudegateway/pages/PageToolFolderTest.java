package fr.claudegateway.pages;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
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
import org.mockito.ArgumentCaptor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceExecutionTarget;
import fr.claudegateway.atelier.WorkspaceService;
import fr.claudegateway.runner.audit.RunnerAuditService;
import fr.claudegateway.runner.channel.RunnerCallResult;
import fr.claudegateway.runner.channel.RunnerTarget;
import fr.claudegateway.runner.exec.RunnerToolGateway;

/** {@code page_publish} en mode dossier (F-291 / SF-291-02) : listing, entrée, bornes, messages. */
class PageToolFolderTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String DIR = "security-assessment/reports";

    private final UUID userId = UUID.randomUUID();
    private PageService pageService;
    private RunnerToolGateway runner;
    private WorkspaceService workspaceService;
    private PageToolExecutor executor;
    private Workspace workspace;
    private RunnerTarget target;

    @BeforeEach
    void setUp() {
        pageService = mock(PageService.class);
        runner = mock(RunnerToolGateway.class);
        workspaceService = mock(WorkspaceService.class);
        executor = new PageToolExecutor(pageService, runner, mock(RunnerAuditService.class), workspaceService,
                PageLimits.defaults(), null);
        workspace = new Workspace();
        workspace.setId(UUID.randomUUID());
        workspace.setUserId(userId);
        workspace.setHostId(UUID.randomUUID());
        workspace.setProjectPath("projet");
        workspace.setExecutionTarget(WorkspaceExecutionTarget.RUNNER);
        target = new RunnerTarget(workspace.getHostId(), workspace.getId(), "projet");
        Page page = Page.builder().id(UUID.randomUUID()).userId(userId).title("Audit").build();
        when(pageService.publish(any(), any(), any(), any(), any(), anyMap()))
                .thenReturn(new PageService.PublishedPage(page, PageVersion.builder().version(1).build()));
    }

    private static JsonNode json(String raw) throws Exception {
        return MAPPER.readTree(raw);
    }

    private static RunnerCallResult ok(String content, boolean truncated) {
        return new RunnerCallResult(true, content, truncated, null, 1L, (long) content.length(), null, null, "", false);
    }

    /** Le poste contient ces fichiers sous le dossier ; chacun se lit avec son propre nom pour contenu. */
    private void machine(List<String> names) {
        List<String> lines = new ArrayList<>();
        for (String name : names) {
            lines.add(DIR + "/" + name);
            when(runner.readFile(eq(target), anyString(), eq(DIR + "/" + name)))
                    .thenReturn(ok("<p>" + name + "</p>", false));
        }
        when(runner.glob(eq(target), anyString(), any())).thenReturn(ok(String.join("\n", lines), false));
    }

    @SuppressWarnings("unchecked")
    private Map<String, byte[]> published(StringBuilder html) {
        ArgumentCaptor<Map<String, byte[]>> files = ArgumentCaptor.forClass(Map.class);
        ArgumentCaptor<String> entry = ArgumentCaptor.forClass(String.class);
        verify(pageService).publish(any(), any(), any(), any(), entry.capture(), files.capture());
        html.append(entry.getValue());
        return files.getValue();
    }

    @Test
    @DisplayName("CA1 — 43 pages, css et image : un seul listing, entrée dashboard.html, rangée aussi sous son nom")
    void publishesTheAuditFolder() throws Exception {
        List<String> names = new ArrayList<>();
        SiteFixture.sisters().keySet().stream().filter(n -> !n.endsWith(".png")).forEach(names::add);
        machine(names);
        byte[] png = SiteFixture.sisters().get("logo.png");
        when(runner.glob(eq(target), anyString(), any())).thenReturn(ok(String.join("\n",
                names.stream().map(n -> DIR + "/" + n).toList()) + "\n" + DIR + "/logo.png", false));
        when(runner.readFileBytes(eq(target), anyString(), eq(DIR + "/logo.png"), anyLong(), anyInt()))
                .thenReturn(new RunnerCallResult(true, Base64.getEncoder().encodeToString(png), false, null, 1L,
                        (long) png.length, null, null, "", false));

        PageToolExecutor.Outcome outcome = executor.execute(userId, workspace, "c1",
                json("{\"title\":\"Audit AWS\",\"folder\":\"" + DIR + "/\"}"));

        assertThat(outcome.error()).as(outcome.content()).isFalse();
        assertThat(outcome.content()).contains("Site publié").contains("43 pages").contains("46 fichiers")
                .contains("entrée dashboard.html");
        StringBuilder html = new StringBuilder();
        Map<String, byte[]> files = published(html);
        assertThat(html.toString()).isEqualTo("<p>dashboard.html</p>");
        assertThat(files).hasSize(45).containsKeys("dashboard.html", "findings.html", "style.css", "logo.png");
        assertThat(files.get("logo.png")).isEqualTo(png);
        verify(runner).glob(eq(target), eq("c1#ls"), any());
    }

    @Test
    @DisplayName("CA2 — index.html préféré et non joint ; entry l'emporte ; ambiguïté ou entry inconnue : refus clair")
    void entryChoice() throws Exception {
        machine(List.of("index.html", "dashboard.html", "b.html"));
        executor.execute(userId, workspace, "c1", json("{\"title\":\"T\",\"folder\":\"" + DIR + "\"}"));
        StringBuilder html = new StringBuilder();
        assertThat(published(html)).containsOnlyKeys("dashboard.html", "b.html");
        assertThat(html.toString()).isEqualTo("<p>index.html</p>");

        setUp();
        machine(List.of("a.html", "b.html"));
        PageToolExecutor.Outcome ambiguous = executor.execute(userId, workspace, "c1",
                json("{\"title\":\"T\",\"folder\":\"" + DIR + "\"}"));
        assertThat(ambiguous.error()).isTrue();
        assertThat(ambiguous.content()).contains("précise entry").contains("a.html, b.html");
        PageToolExecutor.Outcome unknown = executor.execute(userId, workspace, "c1",
                json("{\"title\":\"T\",\"folder\":\"" + DIR + "\",\"entry\":\"z.html\"}"));
        assertThat(unknown.content()).contains("entry « z.html » n'est pas une page");
        PageToolExecutor.Outcome chosen = executor.execute(userId, workspace, "c1",
                json("{\"title\":\"T\",\"folder\":\"" + DIR + "\",\"entry\":\"b.html\"}"));
        assertThat(chosen.error()).isFalse();
        assertThat(published(new StringBuilder())).containsOnlyKeys("a.html", "b.html");
    }

    @Test
    @DisplayName("CA3 — sous-dossiers et extensions non servies : ignorés, et dits")
    void ignoredFilesAreTold() throws Exception {
        machine(List.of("index.html", "gen_reports.py", "raw/data.json"));

        PageToolExecutor.Outcome outcome = executor.execute(userId, workspace, "c1",
                json("{\"title\":\"T\",\"folder\":\"" + DIR + "\"}"));

        assertThat(outcome.content()).contains("1 fichier(s) de sous-dossiers").contains("gen_reports.py");
        assertThat(published(new StringBuilder())).isEmpty();
    }

    @Test
    @DisplayName("CA4 — bornes : 201 fichiers refusés avant toute lecture ; plus de 8 Mo refusé")
    void limits() throws Exception {
        List<String> many = new ArrayList<>();
        for (int i = 0; i < 201; i++) {
            many.add("p" + i + ".html");
        }
        machine(many);
        PageToolExecutor.Outcome tooMany = executor.execute(userId, workspace, "c1",
                json("{\"title\":\"T\",\"folder\":\"" + DIR + "\",\"entry\":\"p0.html\"}"));
        assertThat(tooMany.error()).isTrue();
        assertThat(tooMany.content()).contains("Dossier trop grand : 200 fichiers au plus").contains("202 retenus");
        verify(runner, never()).readFile(any(), anyString(), anyString());

        setUp();
        machine(List.of("index.html", "big.html"));
        when(runner.readFile(eq(target), anyString(), eq(DIR + "/big.html")))
                .thenReturn(ok("x".repeat(100), false));
        PageToolExecutor small = new PageToolExecutor(pageService, runner, mock(RunnerAuditService.class),
                workspaceService, new PageLimits(50L, null, null, null, null, null), null);
        PageToolExecutor.Outcome tooBig = small.execute(userId, workspace, "c1",
                json("{\"title\":\"T\",\"folder\":\"" + DIR + "\"}"));
        assertThat(tooBig.content()).contains("Dossier trop volumineux").contains("big.html");
        verify(pageService, never()).publish(any(), any(), any(), any(), any(), anyMap());
    }

    @Test
    @DisplayName("erreurs : exclusivité html/path/folder, attachments refusé, chemin invalide, dossier vide, listing tronqué")
    void errors() throws Exception {
        assertThat(executor.execute(userId, workspace, "c", json("{\"title\":\"T\",\"html\":\"<p>\",\"folder\":\"d\"}"))
                .content()).contains("exactement un de html");
        assertThat(executor.execute(userId, workspace, "c",
                json("{\"title\":\"T\",\"folder\":\"d\",\"attachments\":[{\"name\":\"a.css\",\"path\":\"a.css\"}]}"))
                .content()).contains("retire attachments");
        for (String bad : new String[] { "/etc", "../x", "a/../../b", "C:/x" }) {
            assertThat(executor.execute(userId, workspace, "c", json("{\"title\":\"T\",\"folder\":\"" + bad + "\"}"))
                    .content()).contains("Dossier invalide");
        }
        when(runner.glob(eq(target), anyString(), any())).thenReturn(ok("Aucun résultat.", false));
        assertThat(executor.execute(userId, workspace, "c", json("{\"title\":\"T\",\"folder\":\"vide\"}"))
                .content()).contains("Aucune page .html");
        when(runner.glob(eq(target), anyString(), any())).thenReturn(ok("vide/a.html", true));
        assertThat(executor.execute(userId, workspace, "c", json("{\"title\":\"T\",\"folder\":\"vide\"}"))
                .content()).contains("trop grand pour être listé");
    }

    @Test
    @DisplayName("CA5 — page_id : republication du dossier en nouvelle version")
    void republish() throws Exception {
        machine(List.of("index.html"));
        UUID pageId = UUID.randomUUID();

        executor.execute(userId, workspace, "c1",
                json("{\"title\":\"T\",\"folder\":\"" + DIR + "\",\"page_id\":\"" + pageId + "\"}"));

        verify(pageService).publish(any(), eq(pageId), any(), any(), any(), anyMap());
    }

    @Test
    @DisplayName("CA6 — projet hébergé : listing par le stockage, sous l'utilisateur du tour")
    void hostedProject() throws Exception {
        workspace.setExecutionTarget(WorkspaceExecutionTarget.SANDBOX);
        when(workspaceService.tree(userId, workspace.getId()))
                .thenReturn(List.of("autre/x.html", DIR + "/index.html", DIR + "/policy.html"));
        when(workspaceService.readFile(eq(userId), eq(workspace.getId()), anyString()))
                .thenAnswer(call -> "<p>" + call.getArgument(2, String.class) + "</p>");

        PageToolExecutor.Outcome outcome = executor.execute(userId, workspace, "c1",
                json("{\"title\":\"T\",\"folder\":\"" + DIR + "\"}"));

        assertThat(outcome.error()).as(outcome.content()).isFalse();
        assertThat(published(new StringBuilder())).containsOnlyKeys("policy.html");
        verify(runner, never()).glob(any(), anyString(), any());
    }

    @Test
    @DisplayName("le dossier est pris à la lettre dans le motif glob ; catalogue : folder et entry")
    void globEscapingAndCatalog() {
        assertThat(PageToolExecutor.escapeGlob("a[1]/b{c}*?")).isEqualTo("a\\[1\\]/b\\{c\\}\\*\\?");
        assertThat(PageToolExecutor.folderPath(" a\\b/./c/ ")).isEqualTo("a/b/c");
        @SuppressWarnings("unchecked")
        Map<String, Object> properties = (Map<String, Object>) PageToolCatalog.definition().inputSchema()
                .get("properties");
        assertThat(properties).containsKeys("folder", "entry", "html", "path");
        assertThat(new String(PageToolCatalog.DESIGN_GUIDE.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8))
                .contains("SITE");
    }
}
