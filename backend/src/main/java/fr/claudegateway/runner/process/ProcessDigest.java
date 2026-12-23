package fr.claudegateway.runner.process;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * <b>Ce que l'agent lit d'un travail de fond</b> (F-293 / SF-293-03) : un texte court, une ligne de tête par process,
 * calculé à l'instant de la lecture (pourcentage, débit, fin estimée, silence). Fonctions pures.
 */
public final class ProcessDigest {

    /** Un process en cours qui ne dit rien depuis ce délai est « silencieux ». */
    static final Duration SILENT_AFTER = Duration.ofMinutes(5);

    /** Au plus ce nombre de tâches nommées dans la note de fin de tour (F-308 / SF-308-02). */
    static final int MAX_TURN_NOTE = 5;

    private ProcessDigest() {
    }

    /**
     * <b>Note de fin de tour</b> (F-308 / SF-308-02) : ce que le relevé du tour dit des tâches de fond
     * <b>encore en cours</b>, pour qu'un tour ne se termine pas en silence en en laissant filer une. Chaîne
     * vide si aucune n'est en cours. Les tâches finies/en échec/arrêtées ne sont pas listées (leur état est
     * déjà fidèle — F-293). Fonction pure.
     */
    public static String turnNote(List<BackgroundProcessView> processes, OffsetDateTime now) {
        List<BackgroundProcessView> running = processes.stream()
                .filter(p -> "RUNNING".equals(p.state()))
                .toList();
        if (running.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder("\n\n");
        out.append(running.size() == 1 ? "1 tâche de fond encore en cours :"
                : running.size() + " tâches de fond encore en cours :");
        int shown = 0;
        for (BackgroundProcessView p : running) {
            if (shown == MAX_TURN_NOTE) {
                out.append("\n- … (").append(running.size() - MAX_TURN_NOTE).append(" de plus)");
                break;
            }
            out.append("\n- ").append(p.name()).append(" — ").append(stateLabel(p, now))
                    .append(" — depuis ").append(duration(Duration.between(p.startedAt(), now)));
            shown++;
        }
        return out.toString();
    }

    /** Le texte rendu à l'agent pour une liste de process. */
    public static String describe(List<BackgroundProcessView> processes, OffsetDateTime now, UUID workspaceId) {
        if (processes.isEmpty()) {
            return "Aucun travail de fond suivi sur ce poste (ni en cours, ni fini depuis 24 h). Un script qui ne "
                    + "publie pas sa progression (CG_PROGRESS) et n'a pas été lancé avec run_in_background n'est "
                    + "pas visible.";
        }
        StringBuilder out = new StringBuilder();
        long running = processes.stream().filter(p -> "RUNNING".equals(p.state())).count();
        out.append(processes.size()).append(processes.size() > 1 ? " travaux de fond" : " travail de fond")
                .append(" (").append(running).append(" en cours) :\n");
        for (BackgroundProcessView p : processes) {
            out.append("- ").append(p.name()).append(" — ").append(stateLabel(p, now));
            String progress = progressLabel(p);
            if (progress != null) {
                out.append(" — ").append(progress);
            }
            if (p.step() != null) {
                out.append(" — étape : ").append(p.step());
            }
            if ("RUNNING".equals(p.state()) || p.endedAt() == null) {
                // En cours : temps écoulé depuis le début, calculé par rapport à maintenant.
                out.append(" — depuis ").append(duration(Duration.between(p.startedAt(), now)));
            } else {
                // Terminée (F-308 / SF-308-03) : l'âge est le temps écoulé DEPUIS LA FIN, recalculé à l'appel —
                // sinon une tâche de la veille s'affichait encore « depuis 3 min » (son temps d'exécution).
                // Le temps d'exécution reste lisible entre parenthèses.
                out.append(" — ").append(sinceEnd(p.endedAt(), now))
                        .append(" (a tourné ").append(duration(Duration.between(p.startedAt(), p.endedAt())))
                        .append(')');
            }
            String eta = "RUNNING".equals(p.state()) ? etaLabel(p, now) : null;
            if (eta != null) {
                out.append(" — ").append(eta);
            }
            if (p.exitCode() != null) {
                out.append(" — code ").append(p.exitCode());
            }
            if (workspaceId != null && workspaceId.equals(p.workspaceId())) {
                out.append(" [ce sujet]");
            } else if (p.workspaceName() != null) {
                out.append(" [sujet ").append(p.workspaceName()).append(']');
            }
            out.append('\n');
            if (p.message() != null) {
                out.append("  message : ").append(p.message()).append('\n');
            }
            if (p.tail() != null && !p.tail().isEmpty()) {
                out.append("  dernières lignes :\n");
                for (String line : p.tail()) {
                    out.append("    ").append(line).append('\n');
                }
            }
        }
        return out.toString().stripTrailing();
    }

    static String stateLabel(BackgroundProcessView p, OffsetDateTime now) {
        return switch (p.state()) {
            case "DONE" -> "fini";
            case "FAILED" -> "échec";
            case "KILLED" -> "arrêté";
            case "LOST" -> "perdu de vue";
            default -> {
                Duration silent = p.lastSignalAt() == null ? Duration.ZERO : Duration.between(p.lastSignalAt(), now);
                yield silent.compareTo(SILENT_AFTER) > 0 ? "en cours, silencieux depuis " + duration(silent)
                        : "en cours";
            }
        };
    }

    /** « 12/43 comptes (28 %) », « 12 comptes », ou rien. */
    static String progressLabel(BackgroundProcessView p) {
        if (p.done() == null) {
            return null;
        }
        String unit = p.unit() == null ? "" : " " + p.unit();
        if (p.total() != null && p.total() > 0) {
            if ("%".equals(p.unit())) {
                return number(p.done()) + " %";
            }
            return number(p.done()) + "/" + number(p.total()) + unit + " (" + percent(p.done(), p.total()) + " %)";
        }
        return number(p.done()) + unit;
    }

    /** « fin estimée dans 14 min » quand un total est connu et qu'on a avancé ; sinon rien. */
    static String etaLabel(BackgroundProcessView p, OffsetDateTime now) {
        if (p.done() == null || p.total() == null || p.total() <= 0 || p.done() <= 0 || p.done() >= p.total()) {
            return null;
        }
        long elapsed = Duration.between(p.startedAt(), now).toSeconds();
        if (elapsed <= 0) {
            return null;
        }
        double rate = p.done() / elapsed;
        long remaining = Math.round((p.total() - p.done()) / rate);
        return "fin estimée dans " + duration(Duration.ofSeconds(remaining));
    }

    static long percent(double done, double total) {
        return Math.min(100, Math.round(done * 100 / total));
    }

    static String number(double value) {
        return value == Math.rint(value) ? Long.toString((long) value) : String.format(Locale.FRANCE, "%.1f", value);
    }

    /**
     * Temps écoulé <b>depuis la fin</b> d'une tâche, recalculé à l'appel (F-308 / SF-308-03) : « il y a 17 h »,
     * ou « à l'instant » sous une minute (et jamais de durée négative si {@code now} précède {@code endedAt}).
     */
    static String sinceEnd(OffsetDateTime endedAt, OffsetDateTime now) {
        Duration since = Duration.between(endedAt, now);
        if (since.isNegative() || since.toSeconds() < 60) {
            return "à l'instant";
        }
        return "il y a " + duration(since);
    }

    /** « 45 s », « 12 min », « 2 h 05 », « 3 j ». */
    static String duration(Duration d) {
        long s = Math.max(0, d.toSeconds());
        if (s < 60) {
            return s + " s";
        }
        if (s < 3600) {
            return (s / 60) + " min";
        }
        if (s < 86_400) {
            return (s / 3600) + " h " + String.format("%02d", (s % 3600) / 60);
        }
        return (s / 86_400) + " j";
    }
}
