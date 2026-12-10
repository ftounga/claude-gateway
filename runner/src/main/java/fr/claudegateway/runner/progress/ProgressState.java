package fr.claudegateway.runner.progress;

/**
 * Ce qu'un process a dit de lui selon la convention {@code CG_PROGRESS} (F-293 / SF-293-02), lignes fusionnées :
 * chaque ligne <b>complète</b> les précédentes, un champ absent garde sa valeur. Immuable.
 *
 * @param name  nom affiché, ou {@code null}
 * @param step  étape en cours
 * @param done  fait, {@code >= 0}
 * @param total total, {@code > 0}
 * @param unit  unité de {@code done}/{@code total}
 * @param msg   dernier message
 * @param state {@code running}, {@code done} ou {@code failed}, ou {@code null} (en cours)
 * @param exit  code de fin
 * @param pid   process à surveiller
 * @param log   chemin d'un journal dont on montre la fin
 */
public record ProgressState(String name, String step, Double done, Double total, String unit, String msg,
        String state, Integer exit, Long pid, String log) {

    /** Rien de dit. */
    public static final ProgressState EMPTY = new ProgressState(null, null, null, null, null, null, null, null, null,
            null);

    /** Cette ligne, posée sur ce qui était déjà dit. */
    public ProgressState merge(ProgressState next) {
        if (next == null) {
            return this;
        }
        return new ProgressState(
                next.name != null ? next.name : name,
                next.step != null ? next.step : step,
                next.done != null ? next.done : done,
                next.total != null ? next.total : total,
                next.unit != null ? next.unit : unit,
                next.msg != null ? next.msg : msg,
                next.state != null ? next.state : state,
                next.exit != null ? next.exit : exit,
                next.pid != null ? next.pid : pid,
                next.log != null ? next.log : log);
    }

    /** Vrai si rien n'a été dit. */
    public boolean empty() {
        return equals(EMPTY);
    }

    /** Vrai si le process a déclaré sa fin. */
    public boolean ended() {
        return "done".equals(state) || "failed".equals(state);
    }
}
