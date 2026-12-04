package fr.claudegateway.presentations;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Component;

import fr.claudegateway.atelier.storage.WorkspaceStorage;

/**
 * <b>Le contenu des présentations dans le stockage objet</b> (F-129 / SF-129-02).
 *
 * <p>Réemploi du stockage existant — S3 en cluster, mémoire en dev et en test —, sous un préfixe à lui,
 * comme les pages (F-109) et les médias de réunion (F-128). Aucun bucket, aucun droit nouveau à
 * déployer.</p>
 *
 * <p><b>L'isolation est dans la clé</b> : {@code presentations/{userId}/{presentationId}/…} est toujours
 * reconstruite depuis un utilisateur et une présentation déjà vérifiés par le service.</p>
 *
 * <p><b>Versions (F-280 / SF-280-01)</b> : chaque version vit sous {@code …/v{N}/} ({@code presentation.pptx},
 * {@code slides/0001.png}…) et n'est jamais réécrite. Les présentations publiées avant F-280 ont leurs objets à
 * l'<b>ancienne adresse</b> ({@code …/{presentationId}/presentation.pptx}, {@code …/slides/}) : ils sont relus en
 * repli pour la version 1 seulement, sans copie.</p>
 */
@Component
public class PresentationStore {

    static final String PREFIX = "presentations/";

    private static final String PPTX = "presentation.pptx";

    /** Le sous-dossier des images de slides (F-129 / SF-129-03). */
    static final String SLIDES = "slides/";

    /** Le content-type OpenXML d'un .pptx. */
    public static final String PPTX_CONTENT_TYPE =
            "application/vnd.openxmlformats-officedocument.presentationml.presentation";

    private final WorkspaceStorage storage;

    public PresentationStore(WorkspaceStorage storage) {
        this.storage = storage;
    }

    /** Écrit le fichier {@code .pptx} d'une version. */
    public void putPptx(UUID userId, UUID presentationId, int version, byte[] content) {
        storage.putFile(pptxKey(userId, presentationId, version), content, PPTX_CONTENT_TYPE);
    }

    /** Le {@code .pptx} d'une version (repli sur l'ancienne adresse pour la version 1), ou vide. */
    public Optional<byte[]> pptx(UUID userId, UUID presentationId, int version) {
        Optional<byte[]> content = storage.getFile(pptxKey(userId, presentationId, version));
        if (content.isEmpty() && version == 1) {
            return storage.getFile(legacyRoot(userId, presentationId) + PPTX);
        }
        return content;
    }

    /** Efface tout le contenu d'une présentation (toutes ses versions, ancienne adresse comprise). */
    public void deletePresentation(UUID userId, UUID presentationId) {
        storage.deletePrefix(legacyRoot(userId, presentationId));
    }

    /** Efface le contenu d'une version (purge au-delà du nombre conservé). */
    public void deleteVersion(UUID userId, UUID presentationId, int version) {
        storage.deletePrefix(versionRoot(userId, presentationId, version));
        if (version == 1) {
            String legacy = legacyRoot(userId, presentationId);
            storage.deletePrefix(legacy + SLIDES);
            storage.deletePrefix(legacy + PPTX);
        }
    }

    // ---------------------------------------------------------------- slides (SF-129-03)

    /** Écrit une image de slide d'une version, numérotée à partir de 1. */
    public void putSlide(UUID userId, UUID presentationId, int version, int index, byte[] content,
            String contentType) {
        storage.putFile(slideKey(userId, presentationId, version, index), content, contentType);
    }

    /** Une image de slide (1-based) d'une version (repli sur l'ancienne adresse pour la version 1), ou vide. */
    public Optional<byte[]> slide(UUID userId, UUID presentationId, int version, int index) {
        Optional<byte[]> content = storage.getFile(slideKey(userId, presentationId, version, index));
        if (content.isEmpty() && version == 1) {
            return storage.getFile(legacyRoot(userId, presentationId) + SLIDES + slideName(index));
        }
        return content;
    }

    /** La clé du {@code .pptx} d'une version. */
    static String pptxKey(UUID userId, UUID presentationId, int version) {
        return versionRoot(userId, presentationId, version) + PPTX;
    }

    /** La clé d'une image de slide (1-based), zéro-remplie pour un tri lexicographique stable. */
    static String slideKey(UUID userId, UUID presentationId, int version, int index) {
        return versionRoot(userId, presentationId, version) + SLIDES + slideName(index);
    }

    /** Les clés d'images de slides d'une version, triées. Utilitaire de test/inspection. */
    List<String> slideKeys(UUID userId, UUID presentationId, int version) {
        return storage.listKeys(versionRoot(userId, presentationId, version) + SLIDES).stream().sorted()
                .toList();
    }

    private static String slideName(int index) {
        return String.format("%04d", index) + ".png";
    }

    private static String versionRoot(UUID userId, UUID presentationId, int version) {
        return legacyRoot(userId, presentationId) + "v" + version + "/";
    }

    private static String legacyRoot(UUID userId, UUID presentationId) {
        return PREFIX + userId + "/" + presentationId + "/";
    }
}
