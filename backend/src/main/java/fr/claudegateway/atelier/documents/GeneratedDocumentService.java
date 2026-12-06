package fr.claudegateway.atelier.documents;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceRepository;
import fr.claudegateway.atelier.storage.WorkspaceStorage;
import fr.claudegateway.pages.PageService;

/**
 * <b>L'espace Documents du sujet</b> (F-281 / SF-281-01) : range les PDF imprimés par {@code page_pdf} et les
 * Word / Excel construits par {@code build_document} / {@code build_spreadsheet}, au moment où la gateway tient
 * déjà leurs octets, et les relit pour l'écran.
 *
 * <ul>
 *   <li><b>PDF</b> : un document par (sujet, page d'origine) ; <b>sa version = la version de la page imprimée</b>.
 *       Réimprimer une version déjà rangée ne crée rien.</li>
 *   <li><b>Word / Excel</b> : un document par (sujet, type, nom déposé) ; chaque construction = version N+1.</li>
 *   <li><b>Best-effort</b> : le rangement ne lève jamais vers l'outil — il a déjà rendu son service. Au-delà de
 *       {@link #MAX_BYTES} rien n'est rangé ; au-delà de {@link #MAX_VERSIONS} la plus ancienne s'efface.</li>
 * </ul>
 *
 * <p>Octets sous {@code documents-generes/{userId}/{workspaceId}/{documentId}/v{n}.{ext}} (clé reconstruite, jamais
 * lue d'un champ client). Purge : préfixe effacé par {@code WorkspaceService.delete}, lignes en cascade.</p>
 */
@Service
public class GeneratedDocumentService {

    private static final Logger log = LoggerFactory.getLogger(GeneratedDocumentService.class);

    static final String PREFIX = "documents-generes/";
    /** Taille maximale d'une version rangée. */
    static final long MAX_BYTES = 30L * 1024 * 1024;
    /** Nombre maximal de versions gardées par document. */
    static final int MAX_VERSIONS = 20;
    static final int MAX_TITLE = 120;
    static final int MAX_FILE_NAME = 255;

    private final GeneratedDocumentRepository documents;
    private final GeneratedDocumentVersionRepository versions;
    private final WorkspaceStorage storage;
    private final WorkspaceRepository workspaces;

    public GeneratedDocumentService(GeneratedDocumentRepository documents, GeneratedDocumentVersionRepository versions,
            WorkspaceStorage storage, WorkspaceRepository workspaces) {
        this.documents = documents;
        this.versions = versions;
        this.storage = storage;
        this.workspaces = workspaces;
    }

    // ------------------------------------------------------------------ rangement

    /**
     * Range le PDF d'une version de page.
     *
     * @return la version rangée (celle de la page), y compris si elle l'était déjà ; vide si rien n'a pu l'être
     */
    public OptionalInt recordPdf(UUID userId, UUID workspaceId, UUID pageId, String title, int pageVersion,
            byte[] pdf) {
        if (userId == null || workspaceId == null || pageId == null || pageVersion < 1 || !storable(pdf)) {
            return OptionalInt.empty();
        }
        try {
            String cleanTitle = cleanTitle(title, "Page");
            GeneratedDocument document = documents
                    .findFirstByUserIdAndWorkspaceIdAndKindAndSourcePageId(userId, workspaceId,
                            GeneratedDocumentKind.PDF, pageId)
                    .orElseGet(() -> newDocument(userId, workspaceId, GeneratedDocumentKind.PDF, cleanTitle,
                            PageService.slug(cleanTitle) + ".pdf", pageId));
            if (document.getCurrentVersion() > 0 && versions
                    .findByDocumentIdAndUserIdAndVersion(document.getId(), userId, pageVersion).isPresent()) {
                return OptionalInt.of(pageVersion);
            }
            document.setTitle(cleanTitle);
            store(document, pageVersion, pdf);
            return OptionalInt.of(pageVersion);
        } catch (RuntimeException e) {
            log.warn("F-281 : PDF non rangé dans l'espace Documents (page {}, v{}) : {}", pageId, pageVersion,
                    e.getClass().getSimpleName());
            return OptionalInt.empty();
        }
    }

    /**
     * Range un Word / Excel construit par la gateway et déposé dans le projet.
     *
     * @param depositedName le nom sous lequel le fichier a été déposé dans le projet
     * @return la version rangée ; vide si rien n'a pu l'être
     */
    public OptionalInt recordOffice(UUID userId, UUID workspaceId, GeneratedDocumentKind kind, String title,
            String depositedName, byte[] file) {
        if (userId == null || workspaceId == null || kind == null || kind == GeneratedDocumentKind.PDF
                || depositedName == null || depositedName.isBlank() || !storable(file)) {
            return OptionalInt.empty();
        }
        try {
            String fileName = clip(depositedName.strip(), MAX_FILE_NAME);
            String cleanTitle = cleanTitle(title, baseName(fileName));
            GeneratedDocument document = documents
                    .findFirstByUserIdAndWorkspaceIdAndKindAndFileName(userId, workspaceId, kind, fileName)
                    .orElseGet(() -> newDocument(userId, workspaceId, kind, cleanTitle, fileName, null));
            document.setTitle(cleanTitle);
            int next = document.getCurrentVersion() + 1;
            store(document, next, file);
            return OptionalInt.of(next);
        } catch (RuntimeException e) {
            log.warn("F-281 : {} non rangé dans l'espace Documents : {}", kind, e.getClass().getSimpleName());
            return OptionalInt.empty();
        }
    }

    private GeneratedDocument newDocument(UUID userId, UUID workspaceId, GeneratedDocumentKind kind, String title,
            String fileName, UUID pageId) {
        OffsetDateTime now = now();
        return GeneratedDocument.builder().id(UUID.randomUUID()).userId(userId).workspaceId(workspaceId).kind(kind)
                .title(title).fileName(fileName).sourcePageId(pageId).currentVersion(0).createdAt(now)
                .updatedAt(now).build();
    }

    /** Objet d'abord, puis lignes ; enfin la plus ancienne version au-delà de la borne. */
    private void store(GeneratedDocument document, int version, byte[] bytes) {
        UUID userId = document.getUserId();
        String key = versionKey(userId, document.getWorkspaceId(), document.getId(), version, document.getKind());
        storage.putFile(key, bytes, document.getKind().contentType());
        document.setCurrentVersion(Math.max(document.getCurrentVersion(), version));
        document.setUpdatedAt(now());
        documents.save(document);
        versions.save(GeneratedDocumentVersion.builder().id(UUID.randomUUID()).documentId(document.getId())
                .userId(userId).version(version).storageKey(key).sizeBytes(bytes.length).createdAt(now()).build());
        List<GeneratedDocumentVersion> kept = versions.findByDocumentIdAndUserIdOrderByVersionDesc(document.getId(),
                userId);
        for (GeneratedDocumentVersion old : kept.subList(Math.min(kept.size(), MAX_VERSIONS), kept.size())) {
            storage.deleteFile(old.getStorageKey());
            versions.delete(old);
        }
    }

    // ------------------------------------------------------------------ lecture

    /** Un document listé : la ligne, le nombre de versions et la taille de la courante. */
    public record Listed(GeneratedDocument document, long versionCount, long sizeBytes) {
    }

    /** Les documents d'un sujet du compte, le plus récent d'abord. */
    public List<Listed> list(UUID userId, UUID workspaceId) {
        return listed(userId, documents.findByUserIdAndWorkspaceIdOrderByUpdatedAtDesc(userId, workspaceId));
    }

    /** Un document listé avec le sujet qui le porte (l'onglet Documents d'un poste, SF-281-03). */
    public record HostListed(Listed listed, UUID workspaceId, String workspaceName) {
    }

    /**
     * Les documents de tous les sujets d'un poste du compte, dans un espace (le terminal Teams = Vigie, les autres =
     * Forge — la règle des pages et des présentations), le plus récent d'abord. Le sujet est relu sous
     * {@code (user_id, host_id)} et le document sous {@code user_id} : un poste d'un autre compte ne rend rien.
     */
    public List<HostListed> listForHost(UUID userId, UUID hostId, boolean teamsTerminal) {
        Map<UUID, Workspace> subjects = new HashMap<>();
        for (Workspace workspace : workspaces.findByUserIdAndHostId(userId, hostId)) {
            if (workspace.isTeamsTerminal() == teamsTerminal) {
                subjects.put(workspace.getId(), workspace);
            }
        }
        if (subjects.isEmpty()) {
            return List.of();
        }
        return listed(userId, documents.findByUserIdAndWorkspaceIdInOrderByUpdatedAtDesc(userId, subjects.keySet()))
                .stream()
                .map(listed -> {
                    Workspace subject = subjects.get(listed.document().getWorkspaceId());
                    return new HostListed(listed, subject.getId(), subject.getName());
                })
                .toList();
    }

    private List<Listed> listed(UUID userId, List<GeneratedDocument> found) {
        return found.stream()
                .map(document -> {
                    List<GeneratedDocumentVersion> all = versions
                            .findByDocumentIdAndUserIdOrderByVersionDesc(document.getId(), userId);
                    return new Listed(document, all.size(), all.isEmpty() ? 0 : all.get(0).getSizeBytes());
                })
                .filter(listed -> listed.versionCount() > 0)
                .toList();
    }

    /** Les versions d'un document du sujet, la plus récente d'abord ; vide si le document est introuvable. */
    public Optional<List<GeneratedDocumentVersion>> versions(UUID userId, UUID workspaceId, UUID documentId) {
        return documents.findByIdAndUserIdAndWorkspaceId(documentId, userId, workspaceId)
                .map(document -> versions.findByDocumentIdAndUserIdOrderByVersionDesc(document.getId(), userId));
    }

    /** Le fichier d'une version, avec son nom et son type. */
    public record File(byte[] content, String fileName, String contentType) {
    }

    /** Le fichier d'une version d'un document du sujet, ou vide. */
    public Optional<File> file(UUID userId, UUID workspaceId, UUID documentId, int version) {
        return documents.findByIdAndUserIdAndWorkspaceId(documentId, userId, workspaceId)
                .flatMap(document -> versions.findByDocumentIdAndUserIdAndVersion(document.getId(), userId, version)
                        .flatMap(stored -> storage.getFile(versionKey(userId, workspaceId, document.getId(),
                                stored.getVersion(), document.getKind())))
                        .map(bytes -> new File(bytes, downloadName(document, version),
                                document.getKind().contentType())));
    }

    // ------------------------------------------------------------------ effacement

    /** Efface un document du sujet (objets puis lignes). */
    @Transactional
    public boolean delete(UUID userId, UUID workspaceId, UUID documentId) {
        Optional<GeneratedDocument> found = documents.findByIdAndUserIdAndWorkspaceId(documentId, userId, workspaceId);
        if (found.isEmpty()) {
            return false;
        }
        storage.deletePrefix(prefixOf(userId, workspaceId) + documentId + "/");
        versions.deleteAll(versions.findByDocumentIdAndUserIdOrderByVersionDesc(documentId, userId));
        documents.delete(found.get());
        return true;
    }

    /** Racine des documents d'un sujet — effacée avec lui ({@code WorkspaceService.delete}). */
    public static String prefixOf(UUID userId, UUID workspaceId) {
        return PREFIX + userId + "/" + workspaceId + "/";
    }

    static String versionKey(UUID userId, UUID workspaceId, UUID documentId, int version, GeneratedDocumentKind kind) {
        return prefixOf(userId, workspaceId) + documentId + "/v" + version + "." + kind.extension();
    }

    /** Le nom proposé au téléchargement : {@code {slug}-v{n}.{ext}}. */
    static String downloadName(GeneratedDocument document, int version) {
        String base = baseName(document.getFileName());
        int slash = base.lastIndexOf('/');
        base = slash >= 0 ? base.substring(slash + 1) : base;
        return PageService.slug(base) + "-v" + version + "." + document.getKind().extension();
    }

    // ------------------------------------------------------------------ nettoyage

    private static boolean storable(byte[] bytes) {
        return bytes != null && bytes.length > 0 && bytes.length <= MAX_BYTES;
    }

    static String cleanTitle(String title, String fallback) {
        String clean = title == null ? "" : title.replaceAll("\\s+", " ").strip();
        if (clean.isEmpty()) {
            clean = fallback == null || fallback.isBlank() ? "Document" : fallback.strip();
        }
        return clip(clean, MAX_TITLE);
    }

    private static String baseName(String fileName) {
        String name = fileName == null ? "" : fileName;
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static String clip(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static OffsetDateTime now() {
        return OffsetDateTime.now(ZoneOffset.UTC);
    }
}
