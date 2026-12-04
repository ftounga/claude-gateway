package fr.claudegateway.presentations;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * <b>La logique des présentations</b> (F-129 / SF-129-02) : valider, ranger le {@code .pptx} dans le
 * stockage objet, tenir l'artefact, servir et supprimer — toujours sous l'isolation {@code user_id}.
 *
 * <p><b>Versions (F-280 / SF-280-01)</b>, patron des pages (F-109) : chaque publication crée une version N+1
 * immuable ({@code .pptx} + slides, écrits d'un seul geste) ; la présentation reflète la dernière ; les
 * {@link PresentationLimits#maxVersions()} dernières sont conservées.</p>
 *
 * <p>Gateway-First : le backend range et sert un fichier produit ailleurs (le terminal). Aucun moteur
 * IA, aucune analyse du contenu du {@code .pptx} ici.</p>
 */
@Service
public class PresentationService {

    /** L'en-tête d'une archive ZIP (un .pptx en est une) : {@code PK\x03\x04}. */
    private static final byte[] ZIP_MAGIC = {0x50, 0x4B, 0x03, 0x04};

    private final PresentationRepository presentations;
    private final PresentationVersionRepository versions;
    private final PresentationStore store;
    private final PresentationLimits limits;

    public PresentationService(PresentationRepository presentations, PresentationVersionRepository versions,
            PresentationStore store, PresentationLimits limits) {
        this.presentations = presentations;
        this.versions = versions;
        this.store = store;
        this.limits = limits;
    }

    /**
     * Publie une présentation, ou une <b>nouvelle version</b> d'une présentation existante du même compte.
     * Le {@code .pptx} et ses slides sont validés <b>avant</b> toute écriture : une publication refusée ne
     * crée aucune version et ne touche pas la courante.
     *
     * @param place            lieu de rangement (utilisateur, espace, poste, projet)
     * @param presentationId   présentation à faire évoluer, ou {@code null} pour une nouvelle
     * @param title            titre court
     * @param description      description d'une phrase, ou {@code null}
     * @param pptx             octets du fichier {@code .pptx}
     * @param slides           images PNG du rendu, dans l'ordre (vide : pas d'aperçu)
     * @return la présentation rangée, sur sa nouvelle version
     */
    @Transactional
    public Presentation publish(PresentationPlace place, UUID presentationId, String title,
            String description, byte[] pptx, List<byte[]> slides) {
        String cleanTitle = title == null ? "" : title.strip();
        if (cleanTitle.isEmpty()) {
            throw new PresentationRejectedException("Le titre est obligatoire.");
        }
        if (cleanTitle.length() > Presentation.MAX_TITLE_LENGTH) {
            cleanTitle = cleanTitle.substring(0, Presentation.MAX_TITLE_LENGTH);
        }
        String cleanDescription = description == null || description.isBlank() ? null
                : description.strip();
        if (cleanDescription != null && cleanDescription.length() > Presentation.MAX_DESCRIPTION_LENGTH) {
            cleanDescription = cleanDescription.substring(0, Presentation.MAX_DESCRIPTION_LENGTH);
        }
        if (pptx == null || pptx.length == 0) {
            throw new PresentationRejectedException("Le fichier .pptx est vide.");
        }
        if (pptx.length > limits.maxPptxBytes()) {
            throw new PresentationRejectedException("Le .pptx dépasse la taille maximale de "
                    + (limits.maxPptxBytes() / (1024 * 1024)) + " Mo.");
        }
        if (!looksLikePptx(pptx)) {
            throw new PresentationRejectedException(
                    "Ce fichier n'est pas un .pptx (format PowerPoint attendu).");
        }
        List<byte[]> images = slides == null ? List.of() : slides;
        validateSlides(images);

        Presentation presentation;
        List<PresentationVersion> kept;
        if (presentationId != null) {
            presentation = presentations.findByIdAndUserId(presentationId, place.userId())
                    .orElseThrow(PresentationNotFoundException::new);
            kept = new ArrayList<>(versions.findByPresentationIdAndUserIdOrderByVersionAsc(presentation.getId(),
                    place.userId()));
        } else {
            presentation = Presentation.builder()
                    .userId(place.userId())
                    .space(place.space())
                    .hostId(place.hostId())
                    .workspaceId(place.workspaceId())
                    // Clé provisoire : la clé définitive dérive de l'id, qui n'existe qu'après le
                    // premier save. La colonne est NOT NULL — on ne peut pas la laisser à null ici.
                    .pptxKey("pending")
                    .currentVersion(1)
                    .build();
            kept = new ArrayList<>();
        }
        presentation.setTitle(cleanTitle);
        presentation.setDescription(cleanDescription);
        // On sauve d'abord pour disposer de l'id (nouvelle présentation).
        Presentation saved = presentations.save(presentation);
        UUID userId = saved.getUserId();

        // Une présentation existante sans ligne de version (impossible après la reprise 280-01) passe tout de
        // même à la suivante : on n'écrase jamais la version affichée.
        int version = !kept.isEmpty() ? kept.get(kept.size() - 1).getVersion() + 1
                : presentationId == null ? 1 : saved.getCurrentVersion() + 1;
        store.putPptx(userId, saved.getId(), version, pptx);
        int index = 1;
        for (byte[] image : images) {
            store.putSlide(userId, saved.getId(), version, index++, image, "image/png");
        }
        Integer slideCount = images.isEmpty() ? null : images.size();
        versions.save(PresentationVersion.builder().id(UUID.randomUUID()).presentationId(saved.getId())
                .userId(userId).version(version).pptxBytes(pptx.length).slideCount(slideCount).build());

        saved.setCurrentVersion(version);
        saved.setPptxKey(PresentationStore.pptxKey(userId, saved.getId(), version));
        saved.setPptxBytes(pptx.length);
        saved.setSlideCount(slideCount);
        Presentation result = presentations.save(saved);

        // Purge au-delà du nombre conservé : les plus anciennes d'abord (la nouvelle compte pour une).
        int overflow = Math.max(0, kept.size() + 1 - limits.maxVersions());
        for (PresentationVersion old : kept.subList(0, Math.min(overflow, kept.size()))) {
            versions.delete(old);
            store.deleteVersion(userId, saved.getId(), old.getVersion());
        }
        return result;
    }

    /** Les présentations d'un lieu, la plus récente d'abord. */
    @Transactional(readOnly = true)
    public List<Presentation> list(UUID userId, UUID hostId, PresentationSpace space) {
        return presentations.findByUserIdAndHostIdAndSpaceOrderByUpdatedAtDesc(userId, hostId, space);
    }

    /** Une présentation, scellée par le propriétaire. */
    @Transactional(readOnly = true)
    public Presentation get(UUID userId, UUID presentationId) {
        return presentations.findByIdAndUserId(presentationId, userId)
                .orElseThrow(PresentationNotFoundException::new);
    }

    /** Les versions conservées d'une présentation du compte, la plus récente d'abord. */
    @Transactional(readOnly = true)
    public List<PresentationVersion> versions(UUID userId, UUID presentationId) {
        Presentation presentation = get(userId, presentationId);
        List<PresentationVersion> all = new ArrayList<>(
                versions.findByPresentationIdAndUserIdOrderByVersionAsc(presentation.getId(), userId));
        java.util.Collections.reverse(all);
        return all;
    }

    /**
     * Une version d'une présentation du compte : la courante pour {@code null} ou ≤ 0, sinon celle demandée.
     *
     * @throws PresentationNotFoundException si la présentation ou la version n'existe pas pour ce compte
     */
    @Transactional(readOnly = true)
    public PresentationVersion version(UUID userId, UUID presentationId, Integer version) {
        Presentation presentation = get(userId, presentationId);
        int wanted = version == null || version <= 0 ? presentation.getCurrentVersion() : version;
        return versions.findByPresentationIdAndUserIdAndVersion(presentation.getId(), userId, wanted)
                .orElseThrow(PresentationNotFoundException::new);
    }

    /** Les octets du {@code .pptx} de la version courante, scellés par le propriétaire. */
    @Transactional(readOnly = true)
    public byte[] pptx(UUID userId, UUID presentationId) {
        return pptx(userId, presentationId, null);
    }

    /** Les octets du {@code .pptx} d'une version (courante pour {@code null}), scellés par le propriétaire. */
    @Transactional(readOnly = true)
    public byte[] pptx(UUID userId, UUID presentationId, Integer version) {
        PresentationVersion wanted = version(userId, presentationId, version);
        return store.pptx(userId, wanted.getPresentationId(), wanted.getVersion())
                .orElseThrow(PresentationNotFoundException::new);
    }

    /** Une image de slide (1-based) de la version courante, scellée par le propriétaire. */
    @Transactional(readOnly = true)
    public byte[] slide(UUID userId, UUID presentationId, int index) {
        return slide(userId, presentationId, null, index);
    }

    /**
     * Une image de slide (1-based) d'une version (courante pour {@code null}), scellée par le propriétaire et
     * bornée par le {@code slide_count} de <b>cette</b> version.
     */
    @Transactional(readOnly = true)
    public byte[] slide(UUID userId, UUID presentationId, Integer version, int index) {
        PresentationVersion wanted = version(userId, presentationId, version);
        if (index < 1 || wanted.getSlideCount() == null || index > wanted.getSlideCount()) {
            throw new PresentationNotFoundException();
        }
        return store.slide(userId, wanted.getPresentationId(), wanted.getVersion(), index)
                .orElseThrow(PresentationNotFoundException::new);
    }

    /** Supprime une présentation, ses versions (en cascade) et tout son contenu objet. */
    @Transactional
    public void delete(UUID userId, UUID presentationId) {
        Presentation presentation = presentations.findByIdAndUserId(presentationId, userId)
                .orElseThrow(PresentationNotFoundException::new);
        presentations.delete(presentation);
        store.deletePresentation(userId, presentation.getId());
    }

    /** Valide le rendu par slides AVANT d'écrire quoi que ce soit : pas de version à moitié rangée. */
    private void validateSlides(List<byte[]> slides) {
        if (slides.size() > limits.maxSlides()) {
            throw new PresentationRejectedException("Trop de slides : " + slides.size()
                    + " (maximum " + limits.maxSlides() + ").");
        }
        for (byte[] image : slides) {
            if (image == null || image.length == 0) {
                throw new PresentationRejectedException("Une image de slide est vide.");
            }
            if (image.length > limits.maxSlideBytes()) {
                throw new PresentationRejectedException("Une image de slide dépasse "
                        + (limits.maxSlideBytes() / (1024 * 1024)) + " Mo.");
            }
        }
    }

    /** Vrai si les octets commencent par l'en-tête ZIP d'un fichier OpenXML. */
    private static boolean looksLikePptx(byte[] content) {
        if (content.length < ZIP_MAGIC.length) {
            return false;
        }
        for (int i = 0; i < ZIP_MAGIC.length; i++) {
            if (content[i] != ZIP_MAGIC[i]) {
                return false;
            }
        }
        return true;
    }

    /** Résolution optionnelle pour les appelants qui tolèrent l'absence. */
    Optional<Presentation> find(UUID userId, UUID presentationId) {
        return presentations.findByIdAndUserId(presentationId, userId);
    }
}
