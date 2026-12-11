package fr.claudegateway.atelier.dashboard;

import java.time.Clock;
import java.time.OffsetDateTime;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import fr.claudegateway.atelier.journey.SubjectJourneyChantier;
import fr.claudegateway.atelier.journey.SubjectJourneyChantierRepository;
import fr.claudegateway.atelier.journey.SubjectJourneyService;

/**
 * <b>Les chantiers inactifs se ferment d'eux-mêmes</b> (F-295 / SF-295-02, décision PO du 09/12) : un chantier ouvert
 * sans aucun geste sur son état depuis {@code app.journey.auto-close.days} jours (14 par défaut) est fermé par la
 * gateway, journalisé ({@code CHANTIER_AUTO_CLOSED}), sans rien perdre, et réouvrable d'un clic ou par écrit.
 *
 * <p><b>Activité</b> = la date de dernier geste de la ligne ({@code updated_at} : plan, étapes, diagnostic,
 * validation, mise au focus) — jamais un message de son fil, qui peut n'y être que par rattachement passif. 14 jours :
 * mesuré en prod le 09/12, une seule reprise réelle sur 1 456 a suivi un silence aussi long. Un chantier dont
 * l'utilisateur a <b>reporté</b> le rappel n'est pas fermé.</p>
 *
 * <p>Tourne au démarrage (la première exécution ferme le stock, sans écriture manuelle en prod) puis chaque nuit.
 * Plusieurs pods : chaque fermeture est une mise à jour conditionnelle, gagnée par un seul. Lecture transverse (tâche
 * de fond), mais chaque fermeture s'écrit sous le {@code user_id} de sa ligne. Coupe-circuit
 * {@code app.journey.auto-close.enabled=false}.</p>
 */
@Component
public class IdleChantierCloser {

    private static final Logger log = LoggerFactory.getLogger(IdleChantierCloser.class);

    /** Chantiers fermés au plus par passage : le reste attend le suivant. */
    static final int MAX_PER_RUN = 500;

    private final SubjectJourneyChantierRepository chantiers;
    private final ChantierSnoozeRepository snoozes;
    private final SubjectJourneyService journeys;
    private final Clock clock;
    private final boolean enabled;
    private final int idleDays;

    public IdleChantierCloser(SubjectJourneyChantierRepository chantiers, ChantierSnoozeRepository snoozes,
            SubjectJourneyService journeys, Clock clock,
            @Value("${app.journey.auto-close.enabled:true}") boolean enabled,
            @Value("${app.journey.auto-close.days:" + SubjectJourneyChantier.AUTO_CLOSE_DAYS + "}") int idleDays) {
        this.chantiers = chantiers;
        this.snoozes = snoozes;
        this.journeys = journeys;
        this.clock = clock;
        this.enabled = enabled;
        this.idleDays = Math.max(1, idleDays);
    }

    /** Le seuil d'inactivité retenu, en jours. */
    public int idleDays() {
        return idleDays;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        runSafely();
    }

    @Scheduled(cron = "${app.journey.auto-close.cron:0 20 4 * * *}")
    public void nightly() {
        runSafely();
    }

    private void runSafely() {
        if (!enabled) {
            return;
        }
        try {
            int closed = run(OffsetDateTime.now(clock));
            if (closed > 0) {
                log.info("Chantiers inactifs depuis {} jours fermés : {}", idleDays, closed);
            }
        } catch (RuntimeException e) {
            log.warn("Fermeture des chantiers inactifs interrompue : {}", e.getClass().getSimpleName());
        }
    }

    /** Un passage, à l'instant {@code now} ; rend le nombre de chantiers fermés par CE passage. */
    public int run(OffsetDateTime now) {
        OffsetDateTime threshold = now.minusDays(idleDays);
        int closed = 0;
        int seen = 0;
        for (SubjectJourneyChantier candidate : chantiers.findByStatusAndUpdatedAtBefore(SubjectJourneyChantier.OPEN,
                threshold)) {
            if (seen++ >= MAX_PER_RUN) {
                break;
            }
            try {
                if (!snoozed(candidate, now) && journeys.autoCloseIdle(candidate, threshold, now)) {
                    closed++;
                }
            } catch (RuntimeException e) {
                log.debug("Chantier inactif non fermé ({})", e.getClass().getSimpleName());
            }
        }
        return closed;
    }

    /** L'utilisateur a reporté le rappel de ce chantier, et le report court encore : il veut attendre. */
    private boolean snoozed(SubjectJourneyChantier c, OffsetDateTime now) {
        return snoozes.findByUserIdAndWorkspaceIdAndChantierNumber(c.getUserId(), c.getWorkspaceId(), c.getNumber())
                .map(s -> s.getSnoozedUntil() != null && s.getSnoozedUntil().isAfter(now))
                .orElse(false);
    }
}
