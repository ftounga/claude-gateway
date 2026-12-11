package fr.claudegateway.office;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import fr.claudegateway.atelier.ProjectFileDeposit;
import fr.claudegateway.atelier.ProjectFileRead;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceExecutionTarget;

/** F-297 / SF-297-01 — lire et modifier un classeur du projet, sans rien installer sur le poste. */
@ExtendWith(MockitoExtension.class)
class SpreadsheetEditToolExecutorTest {

    private static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    @Mock private ProjectFileRead reader;
    @Mock private ProjectFileDeposit deposit;

    private SpreadsheetEditToolExecutor executor;
    private final ObjectMapper mapper = new ObjectMapper();
    private final UUID userId = UUID.randomUUID();
    private final Workspace workspace = new Workspace();

    @BeforeEach
    void setUp() {
        executor = new SpreadsheetEditToolExecutor(reader, deposit);
        workspace.setId(UUID.randomUUID());
        workspace.setUserId(userId);
        workspace.setExecutionTarget(WorkspaceExecutionTarget.RUNNER);
    }

    private void fileIs(String path) {
        when(reader.read(eq(userId), eq(workspace), eq("c1"), eq(path), anyLong(), anyString()))
                .thenReturn(ProjectFileRead.Read.ok(RichWorkbookFixture.build()));
    }

    @Test
    @DisplayName("critère PO : la ligne Edenred France est mise à jour dans une copie, diff montré, poste intact")
    void editWritesCopyWithDiff() throws Exception {
        fileIs("groupe/Classeur Groupe.xlsx");
        when(deposit.deposit(eq(userId), eq(workspace), eq("c1"), anyString(), any(), anyString(), anyString()))
                .thenAnswer(a -> a.getArgument(3));
        ObjectNode input = (ObjectNode) mapper.readTree("""
                {"path":"groupe/Classeur Groupe.xlsx",
                 "set_cells":[{"sheet":"Groupe","ref":"B2","value":1350.75}],
                 "append_rows":{"sheet":"Serveurs","rows":[["srv-03","Linux"]]}}""");

        SpreadsheetEditToolExecutor.Outcome out = executor.execute(userId, workspace, "c1",
                SpreadsheetEditToolCatalog.EDIT_SPREADSHEET, input);

        assertThat(out.error()).as(out.content()).isFalse();
        assertThat(out.content()).contains("« groupe/Classeur Groupe-maj.xlsx »")
                .contains("source « groupe/Classeur Groupe.xlsx » intacte")
                .contains("Groupe!B2 : « 1200.5 » → « 1350.75 »")
                .contains("Serveurs!A4 : (vide) → « srv-03 »")
                .contains("inchangée(s) à l'octet");
        ArgumentCaptor<byte[]> bytes = ArgumentCaptor.forClass(byte[].class);
        verify(deposit).deposit(eq(userId), eq(workspace), eq("c1"), eq("groupe/Classeur Groupe-maj.xlsx"),
                bytes.capture(), eq(XLSX), eq("edit_spreadsheet"));
        assertThat(XlsxSurgery.cells(bytes.getValue(), "Groupe", "B2", 5).get(0).display()).isEqualTo("1350.75");
    }

    @Test
    @DisplayName("output = path écrase l'original, et le dit")
    void overwriteIsExplicit() throws Exception {
        fileIs("g.xlsx");
        when(deposit.deposit(eq(userId), eq(workspace), eq("c1"), eq("g.xlsx"), any(), anyString(), anyString()))
                .thenReturn("g.xlsx");
        SpreadsheetEditToolExecutor.Outcome out = executor.execute(userId, workspace, "c1", "edit_spreadsheet",
                mapper.readTree("{\"path\":\"g.xlsx\",\"output\":\"g.xlsx\",\"set_cells\":[{\"ref\":\"B3\",\"value\":1}]}"));
        assertThat(out.content()).contains("l'original est remplacé");
    }

    @Test
    @DisplayName("lecture : find rend la cellule ET sa ligne ; plage rendue ligne par ligne")
    void readFindsRow() throws Exception {
        fileIs("g.xlsx");
        SpreadsheetEditToolExecutor.Outcome found = executor.execute(userId, workspace, "c1", "read_spreadsheet",
                mapper.readTree("{\"path\":\"g.xlsx\",\"find\":\"edenred france\"}"));
        assertThat(found.content()).contains("feuille « Serveurs » (A1:B3), tableaux : TServeurs (A1:B3)")
                .contains("Groupe!A2 — ligne 2 : A2=« Edenred France » | B2=« 1200.5 » | C2=« =B2*2 [2401] »");
        SpreadsheetEditToolExecutor.Outcome range = executor.execute(userId, workspace, "c1", "read_spreadsheet",
                mapper.readTree("{\"path\":\"g.xlsx\",\"sheet\":\"Serveurs\",\"range\":\"A1:B2\"}"));
        assertThat(range.content()).contains("1 : A1=« Serveur » | B1=« OS »").contains("2 : A2=« srv-01 »");
        verifyNoInteractions(deposit);
    }

    @Test
    @DisplayName("refus avant toute lecture : chemin absolu, remontée, format non pris en charge")
    void refusesBadPathsWithoutReading() throws Exception {
        for (String path : new String[] {"/etc/x.xlsx", "../x.xlsx", "C:/x.xlsx", "a.xls", "a.xlsb", "a.csv"}) {
            SpreadsheetEditToolExecutor.Outcome out = executor.execute(userId, workspace, "c1", "read_spreadsheet",
                    mapper.readTree("{\"path\":\"" + path + "\"}"));
            assertThat(out.error()).as(path).isTrue();
        }
        verifyNoInteractions(reader);
    }

    @Test
    @DisplayName("sortie hors projet ou d'une autre extension : refus, rien n'est écrit")
    void refusesBadOutput() throws Exception {
        fileIs("g.xlsx");
        assertThat(executor.execute(userId, workspace, "c1", "edit_spreadsheet", mapper.readTree(
                "{\"path\":\"g.xlsx\",\"output\":\"../g.xlsx\",\"set_cells\":[{\"ref\":\"A1\",\"value\":1}]}"))
                .error()).isTrue();
        assertThat(executor.execute(userId, workspace, "c1", "edit_spreadsheet", mapper.readTree(
                "{\"path\":\"g.xlsx\",\"output\":\"g.xlsm\",\"set_cells\":[{\"ref\":\"A1\",\"value\":1}]}"))
                .content()).contains("extension");
        verify(deposit, never()).deposit(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("refus de la chirurgie et échec du dépôt : dits, jamais un faux succès")
    void namedFailures() throws Exception {
        fileIs("g.xlsx");
        SpreadsheetEditToolExecutor.Outcome refused = executor.execute(userId, workspace, "c1", "edit_spreadsheet",
                mapper.readTree("{\"path\":\"g.xlsx\",\"set_cells\":[{\"sheet\":\"Nope\",\"ref\":\"A1\",\"value\":1}]}"));
        assertThat(refused.error()).isTrue();
        assertThat(refused.content()).contains("Feuille « Nope » introuvable");
        when(deposit.deposit(any(), any(), any(), any(), any(), any(), any())).thenReturn(null);
        SpreadsheetEditToolExecutor.Outcome failed = executor.execute(userId, workspace, "c1", "edit_spreadsheet",
                mapper.readTree("{\"path\":\"g.xlsx\",\"set_cells\":[{\"ref\":\"A1\",\"value\":1}]}"));
        assertThat(failed.error()).isTrue();
        assertThat(failed.content()).contains("ouvert dans Excel");
    }

    @Test
    @DisplayName("projet hébergé : le dépôt reçoit un nom nettoyé, jamais un chemin")
    void hostedDepositsCleanName() throws Exception {
        workspace.setExecutionTarget(WorkspaceExecutionTarget.SANDBOX);
        fileIs("dossier/g.xlsx");
        when(deposit.deposit(any(), any(), any(), anyString(), any(), any(), any())).thenReturn("entrees/g-maj.xlsx");
        executor.execute(userId, workspace, "c1", "edit_spreadsheet",
                mapper.readTree("{\"path\":\"dossier/g.xlsx\",\"set_cells\":[{\"ref\":\"A1\",\"value\":1}]}"));
        verify(deposit).deposit(eq(userId), eq(workspace), eq("c1"), eq("g-maj.xlsx"), any(), eq(XLSX),
                eq("edit_spreadsheet"));
    }
}
