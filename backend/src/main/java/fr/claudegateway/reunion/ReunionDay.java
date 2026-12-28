package fr.claudegateway.reunion;

import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;

import fr.claudegateway.atelier.routine.RoutineService;

/** Le jour du mode réunion (F-306) : celui des routines de fiche, à l'heure de Paris. */
final class ReunionDay {

    static final ZoneId ZONE = ZoneId.of(RoutineService.DEFAULT_TIME_ZONE);

    private ReunionDay() {
    }

    /** Vrai si {@code instant} tombe aujourd'hui : une fiche d'avant se signale comme ancienne. */
    static boolean isToday(OffsetDateTime instant, Clock clock) {
        return instant != null && instant.atZoneSameInstant(ZONE).toLocalDate()
                .equals(LocalDate.now(clock.withZone(ZONE)));
    }
}
