package fr.claudegateway.dictation;

import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import fr.claudegateway.billing.EntitlementSpace;
import fr.claudegateway.billing.SpaceEntitlementService;
import fr.claudegateway.teams.meeting.stt.TranscriptionProperties;
import fr.claudegateway.teams.meeting.stt.TranscriptionProvider;

/**
 * <b>Transcrire un audio déposé</b> (F-309 / SF-309-01) : une tranche d'audio envoyée par un poste, ses
 * répliques horodatées en retour — par le <b>même service que les dictées</b> ({@link TranscriptionProvider}).
 *
 * <p>Relais seulement : ni l'audio ni le texte ne touchent disque, base ou journal.</p>
 */
@Service
public class DepositedAudioService {

    private static final Logger log = LoggerFactory.getLogger(DepositedAudioService.class);

    private final TranscriptionProvider provider;
    private final TranscriptionProperties properties;
    private final SpaceEntitlementService entitlements;

    public DepositedAudioService(TranscriptionProvider provider, TranscriptionProperties properties,
            SpaceEntitlementService entitlements) {
        this.provider = provider;
        this.properties = properties;
        this.entitlements = entitlements;
    }

    /** Le compte du poste a-t-il un terminal (Forge ou Vigie) ? */
    public boolean isAllowed(UUID userId) {
        return entitlements.isEntitled(userId, EntitlementSpace.FORGE)
                || entitlements.isEntitled(userId, EntitlementSpace.VIGIE);
    }

    /** La plus grosse tranche acceptée, en octets. */
    public long maxBytes() {
        return properties.maxAudioBytes();
    }

    public boolean accepts(String contentType) {
        return DictationService.ACCEPTED_TYPES.contains(DictationService.normalize(contentType));
    }

    public TranscriptionProvider.SegmentTranscript transcribe(byte[] audio, String contentType) {
        TranscriptionProvider.SegmentTranscript transcript =
                provider.transcribeSegments(audio, DictationService.normalize(contentType), null);
        log.info("Audio déposé transcrit ({} octets, {} répliques)", audio.length, transcript.segments().size());
        return transcript;
    }
}
