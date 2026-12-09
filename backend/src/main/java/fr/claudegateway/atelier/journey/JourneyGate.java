package fr.claudegateway.atelier.journey;

/**
 * <b>La porte du parcours guidé</b> (F-176 / SF-176-04, décisions Q2 et Q3) — tenue par le harnais,
 * comme la porte de fin de tour : une consigne se fait ignorer, une porte non.
 *
 * <p>En mode <b>Guidé</b> : la lecture et les notes du sujet sont toujours libres ; <b>toute autre
 * modification</b> (édition en branche comprise, et a fortiori l'externe ou l'irréversible) n'est
 * permise qu'en phase <b>Exécution</b>, sur la version <b>validée</b> du plan. Un amendement non
 * revalidé ferme la porte jusqu'au clic de l'utilisateur.</p>
 *
 * <p>En mode <b>Libre</b> : la porte n'existe pas (Q4) — les garde-fous existants seuls s'appliquent.
 * Un sujet <b>clos</b> est revenu en Libre (SF-176-07, D1/D2) : la porte ne s'applique qu'en Guidé
 * <b>actif</b> (Investigation → Vérification).</p>
 */
public final class JourneyGate {

    private JourneyGate() {
    }

    /**
     * Le couloir hors chantier (F-274 / SF-274-01), rappelé à chaque refus : une demande explicite de l'utilisateur n'a
     * pas à attendre un plan.
     */
    static final String OUT_OF_PLAN_HINT = " Si c'est l'utilisateur qui a demandé CE geste explicitement dans ce "
            + "tour : geste_hors_chantier (ses mots exacts), puis refais-le.";

    /**
     * Le motif du refus rendu au modèle, ou {@code null} si l'appel passe.
     *
     * @param journey le parcours du terminal ({@code null} = Libre)
     * @param risk    la classe de l'appel ({@code null} = non soumis à la porte)
     */
    public static String refusal(SubjectJourney journey, JourneyPlan.Risk risk) {
        if (risk == null || risk == JourneyPlan.Risk.LECTURE || risk == JourneyPlan.Risk.NOTES
                || !isClosed(journey)) {
            return null;
        }
        String head = message(journey) + " (PORTE DU PARCOURS GUIDÉ — cette action, " + risk.label()
                + ", n'a pas été exécutée.) ";
        if (!journey.hasOpenFocus()) {
            return head; // jamais atteint : un focus clos n'a plus d'autre chantier ouvert (F-206)
        }
        if (!journey.getOtherOpenChantiers().isEmpty()) {
            // F-206 : plusieurs chantiers — aucun n'est en Exécution sur un plan validé.
            head += "Une modification passe dès qu'UN chantier ouvert est en Exécution sur son plan validé. "
                    + "Chantier " + journey.getChantierNumber() + " (focus) : ";
        }
        Integer validated = journey.getValidatedVersion();
        return head + switch (journey.getPhase()) {
            case INVESTIGATION -> "Phase Investigation : la lecture et les notes du sujet (STATE.md, "
                    + "PLAN-ACTION.md) sont libres, mais rien ne se modifie avant un plan validé. Poursuis "
                    + "l'investigation, puis pose ton diagnostic et ton plan.";
            case PLAN -> (validated != null
                    ? "L'amendement du plan (v" + journey.getPlanVersion() + ") attend la validation de "
                            + "l'utilisateur."
                    : "Le plan (v" + journey.getPlanVersion() + ") attend la validation de l'utilisateur.")
                    + " Attends sa validation (un clic, ou un « go » écrit : valider_plan) : n'essaie pas d'autre "
                    + "chemin pour modifier, et dis-lui que le plan attend sa validation. S'il t'a donné un go "
                    + "explicite dans CE tour (« go », « vas-y », « livre … »), c'est sa validation : valider_plan "
                    + "avec ses mots exacts, puis refais.";
            case EXECUTION -> "Aucun plan validé ne couvre cette modification : amende le plan avec "
                    + "set_subject_plan — same_objective=true s'il garde l'objectif du chantier (appliqué sans "
                    + "clic, à annoncer), sinon il repassera par la validation de l'utilisateur.";
            case VERIFICATION -> "Phase Vérification : on vérifie, on ne modifie plus. Si une correction "
                    + "est nécessaire, amende le plan (set_subject_plan) ou reviens en investigation.";
            case CLOS -> ""; // jamais atteint : un sujet clos n'a plus de porte (SF-176-07)
        } + OUT_OF_PLAN_HINT;
    }

    /**
     * <b>La porte est-elle fermée aux modifications ?</b> (SF-176-07, D2/D5) — la seule source du verrou,
     * lue par la boucle <i>et</i> par l'écran. Fermée en Guidé actif hors Exécution sur le plan validé.
     */
    public static boolean isClosed(SubjectJourney journey) {
        if (journey == null || !journey.isGuided()) {
            return false;
        }
        // F-206 (décision PO) : la porte AGRÈGE les chantiers ouverts — elle s'ouvre dès qu'UN d'entre eux
        // (focus ou autre) est en Exécution sur sa version validée courante.
        boolean anyOpen = false;
        if (journey.hasOpenFocus()) {
            anyOpen = true;
            if (executing(journey.getPhase(), journey.getPlanVersion(), journey.getValidatedVersion())) {
                return false;
            }
        }
        for (SubjectJourneyChantier other : journey.getOtherOpenChantiers()) {
            anyOpen = true;
            if (executing(other.getPhase(), other.getPlanVersion() == null ? 0 : other.getPlanVersion(),
                    other.getValidatedVersion())) {
                return false;
            }
        }
        return anyOpen;
    }

    /** Vrai si un chantier est en Exécution sur sa version validée courante. */
    static boolean executing(JourneyPhase phase, int planVersion, Integer validatedVersion) {
        return phase == JourneyPhase.EXECUTION && validatedVersion != null && validatedVersion == planVersion;
    }

    /**
     * Le message exact du refus (D5), ou {@code null} si la porte est ouverte : « Ce terminal est en mode
     * Guidé, phase X : cette action attend la validation du plan. »
     */
    public static String message(SubjectJourney journey) {
        if (!isClosed(journey)) {
            return null;
        }
        if (journey.getOtherOpenChantiers().isEmpty() && journey.hasOpenFocus()) {
            return "Ce terminal est en mode Guidé, phase " + journey.getPhase().label()
                    + " : cette action attend la validation du plan.";
        }
        // F-206 : plusieurs chantiers ouverts — le message les nomme, par numéro croissant.
        java.util.TreeMap<Integer, String> phases = new java.util.TreeMap<>();
        if (journey.hasOpenFocus()) {
            phases.put(journey.getChantierNumber(), journey.getPhase().label());
        }
        for (SubjectJourneyChantier other : journey.getOtherOpenChantiers()) {
            phases.put(other.getNumber(), other.getPhase() == null ? "?" : other.getPhase().label());
        }
        StringBuilder list = new StringBuilder();
        phases.forEach((n, label) -> list.append(list.isEmpty() ? "" : ", ").append("Chantier ").append(n)
                .append(" · ").append(label));
        return "Ce terminal est en mode Guidé : aucun de ses chantiers ouverts n'est en Exécution sur un plan "
                + "validé (" + list + ") : cette action attend la validation d'un plan.";
    }
}
