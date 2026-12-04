package fr.claudegateway.presentations.dto;

import java.time.OffsetDateTime;

import fr.claudegateway.presentations.PresentationVersion;

/** Une version conservée d'une présentation, telle que l'écran la liste (F-280 / SF-280-01). */
public record PresentationVersionResponse(int version, long pptxBytes, Integer slideCount, OffsetDateTime createdAt) {

    public static PresentationVersionResponse of(PresentationVersion v) {
        return new PresentationVersionResponse(v.getVersion(), v.getPptxBytes(), v.getSlideCount(), v.getCreatedAt());
    }
}
