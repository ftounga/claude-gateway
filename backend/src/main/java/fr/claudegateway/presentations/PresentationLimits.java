package fr.claudegateway.presentations;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Les bornes des présentations (F-129 / SF-129-02, et SF-129-03 pour les slides, F-280 pour les versions).
 * Réglables par configuration ; des valeurs par défaut prudentes pour le coût (stockage + jetons).
 */
@Component
public class PresentationLimits {

    /** Versions conservées par présentation quand la configuration n'en dit rien (comme les pages). */
    static final int DEFAULT_MAX_VERSIONS = 10;

    private final long maxPptxBytes;
    private final int maxSlides;
    private final long maxSlideBytes;
    private final int maxVersions;

    public PresentationLimits(
            @Value("${app.presentations.max-pptx-bytes:26214400}") long maxPptxBytes,
            @Value("${app.presentations.max-slides:100}") int maxSlides,
            @Value("${app.presentations.max-slide-bytes:5242880}") long maxSlideBytes,
            @Value("${app.presentations.max-versions:10}") int maxVersions) {
        this.maxPptxBytes = maxPptxBytes;
        this.maxSlides = maxSlides;
        this.maxSlideBytes = maxSlideBytes;
        this.maxVersions = maxVersions > 0 ? maxVersions : DEFAULT_MAX_VERSIONS;
    }

    /** Taille maximale d'un {@code .pptx} (défaut 25 Mo). */
    public long maxPptxBytes() {
        return maxPptxBytes;
    }

    /** Nombre maximal de slides rendues (défaut 100 — SF-129-03). */
    public int maxSlides() {
        return maxSlides;
    }

    /** Taille maximale d'une image de slide (défaut 5 Mo — SF-129-03). */
    public long maxSlideBytes() {
        return maxSlideBytes;
    }

    /** Versions conservées par présentation ; au-delà, la plus ancienne est purgée (défaut 10 — F-280). */
    public int maxVersions() {
        return maxVersions;
    }
}
