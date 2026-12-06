package fr.claudegateway.atelier.documents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.OptionalInt;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceExecutionTarget;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.WorkspaceService;
import fr.claudegateway.atelier.WorkspaceSource;
import fr.claudegateway.atelier.storage.WorkspaceStorage;
import fr.claudegateway.auth.JwtService;
import fr.claudegateway.user.AuthProvider;
import fr.claudegateway.user.User;
import fr.claudegateway.user.UserRepository;
import fr.claudegateway.user.UserRole;

/**
 * F-281 / SF-281-01 — l'espace Documents du sujet : un PDF porte la version de sa page et reste rattaché à elle ;
 * un Word / Excel prend N+1 à chaque construction ; la liste, les versions, le fichier et la suppression sont
 * isolés par compte ET par sujet ; supprimer le sujet efface objets et lignes.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class GeneratedDocumentApiIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private WorkspaceRepository workspaceRepository;
    @Autowired private WorkspaceService workspaceService;
    @Autowired private GeneratedDocumentService documents;
    @Autowired private GeneratedDocumentRepository documentRepository;
    @Autowired private GeneratedDocumentVersionRepository versionRepository;
    @Autowired private WorkspaceStorage storage;
    @Autowired private JwtService jwtService;

    private static final byte[] PDF_V1 = "%PDF-v1".getBytes(StandardCharsets.UTF_8);
    private static final byte[] PDF_V2 = "%PDF-v2".getBytes(StandardCharsets.UTF_8);

    private UUID aliceId;
    private String aliceToken;
    private UUID aliceSubject;
    private UUID aliceOtherSubject;
    private String bobToken;
    private UUID bobSubject;
    private final UUID pageId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        versionRepository.deleteAll();
        documentRepository.deleteAll();
        workspaceRepository.deleteAll();
        userRepository.deleteAll();
        User alice = seedUser("alice-docs@example.com");
        aliceId = alice.getId();
        aliceToken = jwtService.generateToken(alice);
        aliceSubject = seedSubject(aliceId);
        aliceOtherSubject = seedSubject(aliceId);
        User bob = seedUser("bob-docs@example.com");
        bobToken = jwtService.generateToken(bob);
        bobSubject = seedSubject(bob.getId());
    }

    private User seedUser(String email) {
        return userRepository.save(User.builder().email(email).emailVerified(true)
                .provider(AuthProvider.LOCAL).role(UserRole.ADMIN).build());
    }

    private UUID seedSubject(UUID userId) {
        return workspaceRepository.save(Workspace.builder().userId(userId).name("Sujet").projectPath("sujet")
                .source(WorkspaceSource.LOCAL).executionTarget(WorkspaceExecutionTarget.RUNNER).build()).getId();
    }

    private String base(UUID subject) {
        return "/api/workspaces/" + subject + "/documents";
    }

    private UUID onlyDocument() {
        assertThat(documentRepository.findAll()).hasSize(1);
        return documentRepository.findAll().get(0).getId();
    }

    @Test
    @DisplayName("LE CRITÈRE : le PDF porte la version de sa page ; ses PDF successifs restent rattachés à lui")
    void pdfCarriesThePageVersion() throws Exception {
        assertThat(documents.recordPdf(aliceId, aliceSubject, pageId, "Note d'archi", 3, PDF_V1)).hasValue(3);
        assertThat(documents.recordPdf(aliceId, aliceSubject, pageId, "Note d'archi", 3, PDF_V2)).hasValue(3);
        assertThat(documents.recordPdf(aliceId, aliceSubject, pageId, "Note d'archi (révisée)", 4, PDF_V2))
                .hasValue(4);
        UUID id = onlyDocument();

        mockMvc.perform(get(base(aliceSubject)).contextPath("/api").header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].kind").value("PDF"))
                .andExpect(jsonPath("$[0].title").value("Note d'archi (révisée)"))
                .andExpect(jsonPath("$[0].sourcePageId").value(pageId.toString()))
                .andExpect(jsonPath("$[0].currentVersion").value(4))
                .andExpect(jsonPath("$[0].versionCount").value(2));
        mockMvc.perform(get(base(aliceSubject) + "/" + id + "/versions").contextPath("/api")
                        .header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].version").value(4))
                .andExpect(jsonPath("$[1].version").value(3));
        // La v3 rangée est la PREMIÈRE impression : réimprimer la même version ne l'a pas remplacée.
        mockMvc.perform(get(base(aliceSubject) + "/" + id + "/versions/3/file").contextPath("/api")
                        .header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isOk())
                .andExpect(content().contentType("application/pdf"))
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.startsWith("inline")))
                .andExpect(content().bytes(PDF_V1));
        mockMvc.perform(get(base(aliceSubject) + "/" + id + "/versions/4/file?download=true").contextPath("/api")
                        .header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition",
                        org.hamcrest.Matchers.allOf(org.hamcrest.Matchers.startsWith("attachment"),
                                org.hamcrest.Matchers.containsString("note-d-archi-v4.pdf"))))
                .andExpect(content().bytes(PDF_V2));
    }

    @Test
    @DisplayName("Word / Excel : même nom déposé = même document en N+1 ; un autre type = un autre document")
    void officeVersionsIncrement() {
        byte[] docx = "DOCX".getBytes(StandardCharsets.UTF_8);
        assertThat(documents.recordOffice(aliceId, aliceSubject, GeneratedDocumentKind.DOCX, "CR", "cr.docx", docx))
                .hasValue(1);
        assertThat(documents.recordOffice(aliceId, aliceSubject, GeneratedDocumentKind.DOCX, "CR", "cr.docx", docx))
                .hasValue(2);
        assertThat(documents.recordOffice(aliceId, aliceSubject, GeneratedDocumentKind.XLSX, "Coûts", "c.xlsx", docx))
                .hasValue(1);
        assertThat(documents.list(aliceId, aliceSubject)).hasSize(2);
        assertThat(documents.recordOffice(aliceId, aliceSubject, GeneratedDocumentKind.PDF, "x", "x.pdf", docx))
                .isEmpty();
    }

    @Test
    @DisplayName("bornes : au-delà de 20 versions la plus ancienne s'efface ; un fichier trop gros ou vide n'est pas rangé")
    void boundsAreKept() {
        byte[] docx = "DOCX".getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < GeneratedDocumentService.MAX_VERSIONS + 2; i++) {
            documents.recordOffice(aliceId, aliceSubject, GeneratedDocumentKind.DOCX, "CR", "cr.docx", docx);
        }
        UUID id = onlyDocument();
        assertThat(versionRepository.findByDocumentIdAndUserIdOrderByVersionDesc(id, aliceId))
                .hasSize(GeneratedDocumentService.MAX_VERSIONS)
                .last().extracting(GeneratedDocumentVersion::getVersion).isEqualTo(3);
        assertThat(documents.file(aliceId, aliceSubject, id, 1)).isEmpty();
        assertThat(storage.getFile(GeneratedDocumentService.versionKey(aliceId, aliceSubject, id, 1,
                GeneratedDocumentKind.DOCX))).isEmpty();
        assertThat(documents.recordPdf(aliceId, aliceSubject, pageId, "P", 1, new byte[0])).isEqualTo(OptionalInt.empty());
        assertThat(documents.recordPdf(aliceId, aliceSubject, pageId, "P", 1,
                new byte[(int) GeneratedDocumentService.MAX_BYTES + 1])).isEmpty();
    }

    @Test
    @DisplayName("ISOLATION : un autre compte, ou un autre sujet du même compte, reçoit 404 — indiscernable")
    void isolation() throws Exception {
        documents.recordPdf(aliceId, aliceSubject, pageId, "Note", 1, PDF_V1);
        UUID id = onlyDocument();
        // Bob sur le sujet d'Alice
        mockMvc.perform(get(base(aliceSubject)).contextPath("/api").header("Authorization", "Bearer " + bobToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(get(base(aliceSubject) + "/" + id + "/versions/1/file").contextPath("/api")
                        .header("Authorization", "Bearer " + bobToken))
                .andExpect(status().isNotFound());
        mockMvc.perform(delete(base(aliceSubject) + "/" + id).contextPath("/api")
                        .header("Authorization", "Bearer " + bobToken))
                .andExpect(status().isNotFound());
        // Bob sur son propre sujet, avec le document d'Alice
        mockMvc.perform(get(base(bobSubject)).contextPath("/api").header("Authorization", "Bearer " + bobToken))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
        mockMvc.perform(get(base(bobSubject) + "/" + id + "/versions").contextPath("/api")
                        .header("Authorization", "Bearer " + bobToken))
                .andExpect(status().isNotFound());
        // Alice, mais par un autre de ses sujets
        mockMvc.perform(get(base(aliceOtherSubject) + "/" + id + "/versions/1/file").contextPath("/api")
                        .header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isNotFound());
        // version inexistante
        mockMvc.perform(get(base(aliceSubject) + "/" + id + "/versions/9/file").contextPath("/api")
                        .header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isNotFound());
        assertThat(documentRepository.findAll()).hasSize(1);
    }

    @Test
    @DisplayName("supprimer un document efface ses objets et ses lignes")
    void deleteDocument() throws Exception {
        documents.recordPdf(aliceId, aliceSubject, pageId, "Note", 1, PDF_V1);
        UUID id = onlyDocument();
        mockMvc.perform(delete(base(aliceSubject) + "/" + id).contextPath("/api")
                        .header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isNoContent());
        assertThat(documentRepository.findAll()).isEmpty();
        assertThat(versionRepository.findAll()).isEmpty();
        assertThat(storage.getFile(GeneratedDocumentService.versionKey(aliceId, aliceSubject, id, 1,
                GeneratedDocumentKind.PDF))).isEmpty();
    }

    @Test
    @DisplayName("supprimer le sujet efface ses documents (objets et lignes)")
    void deletingTheSubjectErasesDocuments() {
        documents.recordPdf(aliceId, aliceSubject, pageId, "Note", 1, PDF_V1);
        UUID id = onlyDocument();
        workspaceService.delete(aliceId, aliceSubject);
        assertThat(documentRepository.findAll()).isEmpty();
        assertThat(versionRepository.findAll()).isEmpty();
        assertThat(storage.getFile(GeneratedDocumentService.versionKey(aliceId, aliceSubject, id, 1,
                GeneratedDocumentKind.PDF))).isEmpty();
    }

    // ------------------------------------------------------------------ SF-281-03 : l'onglet Documents du poste

    private UUID seedHostedSubject(UUID userId, UUID hostId, String name, boolean teams) {
        return workspaceRepository.save(Workspace.builder().userId(userId).name(name).projectPath("sujet")
                .source(WorkspaceSource.LOCAL).executionTarget(WorkspaceExecutionTarget.RUNNER).hostId(hostId)
                .teamsTerminal(teams).build()).getId();
    }

    @Test
    @DisplayName("SF-281-03 — l'onglet du poste agrège ses sujets, dans l'espace demandé, avec le sujet de chaque document")
    void hostTabAggregatesSubjects() throws Exception {
        UUID host = UUID.randomUUID();
        UUID first = seedHostedSubject(aliceId, host, "Sujet A", false);
        UUID second = seedHostedSubject(aliceId, host, "Sujet B", false);
        UUID teams = seedHostedSubject(aliceId, host, "Client Teams", true);
        UUID elsewhere = seedHostedSubject(aliceId, UUID.randomUUID(), "Autre poste", false);
        documents.recordPdf(aliceId, first, pageId, "Note", 1, PDF_V1);
        Thread.sleep(5);
        documents.recordOffice(aliceId, second, GeneratedDocumentKind.DOCX, "CR", "cr.docx", PDF_V2);
        documents.recordOffice(aliceId, teams, GeneratedDocumentKind.XLSX, "Coûts", "c.xlsx", PDF_V2);
        documents.recordOffice(aliceId, elsewhere, GeneratedDocumentKind.DOCX, "Ailleurs", "a.docx", PDF_V2);

        mockMvc.perform(get("/api/generated-documents").contextPath("/api").param("hostId", host.toString())
                        .param("space", "FORGE").header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                // le plus récent d'abord : le Word, rangé après le PDF
                .andExpect(jsonPath("$[0].kind").value("DOCX"))
                .andExpect(jsonPath("$[0].workspaceId").value(second.toString()))
                .andExpect(jsonPath("$[0].workspaceName").value("Sujet B"))
                .andExpect(jsonPath("$[0].fileName").value("cr.docx"))
                .andExpect(jsonPath("$[1].kind").value("PDF"))
                .andExpect(jsonPath("$[1].workspaceName").value("Sujet A"))
                .andExpect(jsonPath("$[1].sourcePageId").value(pageId.toString()))
                .andExpect(jsonPath("$[1].currentVersion").value(1))
                .andExpect(jsonPath("$[1].versionCount").value(1));
        mockMvc.perform(get("/api/generated-documents").contextPath("/api").param("hostId", host.toString())
                        .param("space", "vigie").header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].kind").value("XLSX"))
                .andExpect(jsonPath("$[0].workspaceName").value("Client Teams"));
    }

    @Test
    @DisplayName("SF-281-03 — ISOLATION : le poste d'un autre compte ne rend rien ; espace inconnu 400 ; sans jeton 401")
    void hostTabIsolation() throws Exception {
        UUID host = UUID.randomUUID();
        UUID subject = seedHostedSubject(aliceId, host, "Sujet A", false);
        documents.recordPdf(aliceId, subject, pageId, "Note", 1, PDF_V1);

        mockMvc.perform(get("/api/generated-documents").contextPath("/api").param("hostId", host.toString())
                        .param("space", "FORGE").header("Authorization", "Bearer " + bobToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(0)));
        mockMvc.perform(get("/api/generated-documents").contextPath("/api").param("hostId", host.toString())
                        .param("space", "AILLEURS").header("Authorization", "Bearer " + aliceToken))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/generated-documents").contextPath("/api").param("hostId", host.toString())
                        .param("space", "FORGE"))
                .andExpect(status().isUnauthorized());
    }
}
