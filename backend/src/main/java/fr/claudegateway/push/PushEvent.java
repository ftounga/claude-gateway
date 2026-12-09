package fr.claudegateway.push;

/**
 * <b>Le catalogue des événements notifiés</b> (F-185 / SF-185-02) : un type par chose qui vous
 * attend, avec un titre et un corps <b>neutres</b> (D1 de F-185, D4 de F-153) — aucun nom de sujet,
 * aucun contenu de tour ne quitte l'application. Le détail se lit après ouverture authentifiée.
 *
 * <p>Le code ({@link #name()}) voyage dans la charge ({@code data.event}) : la présence (SF-185-03),
 * le centre de notifications (SF-185-04) et les préférences (SF-185-06) s'en servent.</p>
 */
public enum PushEvent {

    /** Le tour s'est terminé normalement : une réponse vous attend. */
    TURN_DONE("Une réponse est prête", "Votre tâche est terminée."),

    /** Le tour est suspendu sur une autorisation ; le silence vaut refus. */
    AUTHORIZATION_REQUESTED("Une autorisation est demandée",
            "Ouvrez l'application pour autoriser ou refuser."),

    /** L'agent pose une question structurée (outil {@code demander}). */
    QUESTION_ASKED("Une question vous attend", "Ouvrez l'application pour répondre."),

    /**
     * Une question attend toujours, deux minutes avant son échéance (SF-185-05) : le dernier filet
     * avant une décision prise par défaut. Toujours émis, même terminal regardé.
     */
    QUESTION_REMINDER("Une question attend toujours",
            "Sans réponse dans 2 minutes, l'agent décidera par défaut.", true),

    /** L'agent a soumis son plan ({@code exit_plan_mode}) : rien n'avance sans votre accord. */
    PLAN_AWAITING("Un plan attend votre accord", "Ouvrez l'application pour l'approuver ou le corriger."),

    /** Le tour se termine sur une décision à confirmer : passation, gouvernance, attente à fermer. */
    VALIDATION_AWAITING("Une validation vous attend", "L'agent vous propose une décision à confirmer."),

    /** Une question ou une autorisation est restée sans réponse : l'agent a tranché par défaut. */
    CONTINUED_WITHOUT_YOU("L'agent a continué sans vous",
            "Une demande est restée sans réponse dans le délai."),

    /** Le tour s'est arrêté sans aboutir : plafond atteint, erreur. */
    WORK_STOPPED("Le travail s'est arrêté", "Ouvrez l'application pour voir pourquoi."),

    /** Le poste ne répond plus : le tour a été arrêté. */
    MACHINE_LOST("Votre poste ne répond plus",
            "Le travail a été arrêté : vérifiez que le poste est allumé et connecté."),

    /** Récapitulatif quotidien (SF-185-07) : des attentes « Demandé » sont à relancer (F-175). */
    ATTENTES_TO_FOLLOW_UP("Des attentes sont à relancer", "Ouvrez la Forge pour les voir."),

    /**
     * Le point du matin (F-180 / SF-180-06) : une échéance est atteinte ou un accès du registre arrive à
     * terme (avec ou sans relance due). Corps neutre : aucun nom d'accès ni de sujet ne quitte l'application.
     */
    ATTENTES_POINT_DU_MATIN("Votre point du matin sur les attentes",
            "Une échéance ou un accès arrive à terme : ouvrez la Forge."),

    /**
     * Une routine du sujet a tourné et rendu compte (F-183 / SF-183-04). Émise même terminal regardé : une
     * routine n'est pas un tour que l'on suit des yeux.
     */
    ROUTINE_DONE("Une routine a rendu compte", "Ouvrez le sujet pour lire son compte rendu.", true),

    /** Une routine s'est arrêtée sans aboutir : budget atteint, échec, interruption (F-183 / SF-183-04). */
    ROUTINE_STOPPED("Une routine s'est arrêtée", "Ouvrez le sujet pour voir pourquoi.", true),

    /** Une routine n'a pas pu tourner : le poste était hors ligne (F-183 / SF-183-04). */
    ROUTINE_MISSED("Une routine n'a pas pu tourner",
            "Le poste était hors ligne : elle repartira à sa reconnexion.", true),

    /** Un chantier lancé en autonome est allé jusqu'au bout : la clôture est proposée (F-219 / SF-219-02). */
    AUTONOMY_DONE("Un chantier autonome est terminé", "Ouvrez le sujet pour le relire et le clore.", true),

    /**
     * Un chantier lancé en autonome s'est arrêté avant la fin : blocage, échec, plafond de tours (F-219 /
     * SF-219-02). Il attend un geste.
     */
    AUTONOMY_STOPPED("Un chantier autonome s'est arrêté", "Ouvrez le sujet pour voir ce qui le bloque.", true),

    /**
     * Récapitulatif quotidien (F-220 / SF-220-05) : des chantiers ouverts sont en sommeil (aucun geste depuis 3 jours,
     * non reportés, sans attente de tiers — F-222 / SF-222-04). Le moins prioritaire du récapitulatif : une seule
     * notification par jour.
     */
    CHANTIERS_DORMANT("Des chantiers sont en sommeil", "Ouvrez la Forge pour les reprendre ou les clore."),

    /**
     * Une veille Jarvis est en panne : sa sonde a échoué deux fois de suite (F-230 / SF-230-02, D6) — une veille
     * muette ne doit pas passer pour « rien de neuf ». Émise même terminal regardé.
     */
    WATCH_BROKEN("Une veille est en panne", "Sa sonde ne répond plus : ouvrez le sujet pour la faire réparer.", true),

    /**
     * Une veille Jarvis a vu bouger quelque chose (F-230 / SF-230-03, D4). Corps neutre : la phrase reste dans
     * l'application ; le clic ouvre Jarvis (F-231) ou, avant lui, le fil du sujet. Émise même terminal regardé.
     */
    WATCH_CHANGED("Une veille a vu du changement", "Ouvrez Jarvis pour l'écouter.", true),

    /**
     * F-244 / SF-244-03 (D6) — le budget de Jarvis du mois a atteint 80 % de son plafond. Une seule par mois ; émise
     * même terminal regardé. Corps neutre, sans montant.
     */
    JARVIS_BUDGET_ALERT("Le budget de Jarvis approche de son plafond",
            "80 % du plafond du mois est atteint : ouvrez Jarvis pour le voir ou le relever.", true),

    /**
     * F-242 / SF-242-02 — Google refuse le mot de passe d'application d'une boîte reliée à Jarvis : la relève est
     * suspendue. Une seule par passage OK → refus ; corps neutre, sans adresse.
     */
    MAIL_AUTH_FAILED("Une boîte mail ne répond plus à Jarvis",
            "Google refuse son mot de passe d'application : ouvrez Jarvis, « Mes boîtes ».", true),

    /**
     * F-243 / SF-243-01 — Google ne reconnaît plus l'adresse iCal d'un agenda (404 : adresse réinitialisée). Une seule
     * par passage OK → cassé ; corps neutre, sans libellé ni adresse.
     */
    CALENDAR_BROKEN("Un agenda ne répond plus à Jarvis",
            "Son adresse iCal a peut-être été réinitialisée : ouvrez Jarvis, « Mes agendas ».", true),

    /**
     * F-247 / SF-247-12 (D16) — le plafond propre de la lecture des captures est atteint : Jarvis cesse de les lire
     * jusqu'au mois suivant. Une seule par mois ; corps neutre, sans montant.
     */
    JARVIS_CAPTURES_CAP("Jarvis a cessé de lire vos captures",
            "Le plafond du mois pour les captures est atteint : ouvrez Jarvis, « Ce que je sais ».", true),

    /**
     * F-247 / SF-247-14 (D16) — le plafond propre des constats rédigés est atteint : ils s'arrêtent jusqu'au mois
     * suivant. Une seule par mois ; corps neutre, sans montant.
     */
    JARVIS_NOTES_CAP("Jarvis a cessé de rédiger ses constats",
            "Le plafond du mois pour les constats est atteint : ouvrez Jarvis, « Ce que je sais ».", true),

    /**
     * F-249 / SF-249-03 — des mails déposés depuis l'Outlook d'un client touchent un sujet en cours. Corps neutre :
     * ni nom de sujet, ni client, ni contenu ; le lien ouvre le sujet. Tue si le sujet est regardé.
     */
    CLIENT_MAILS_ON_SUBJECT("Nouveaux mails sur un sujet en cours", "Ouvrez le sujet pour les voir."),

    /**
     * F-249 / SF-249-05 — le rappel du soir : aucun mail Outlook n'a été déposé aujourd'hui pour un client actif. Corps
     * neutre (aucun nom de client) ; émis même terminal regardé.
     */
    CLIENT_MAIL_DEPOSIT_REMINDER("Pensez à déposer vos mails",
            "Glissez les mails Outlook du jour dans le dossier du poste.", true),

    /**
     * F-249 / SF-249-04 — une réunion (agenda lu ou invitation d'un client) commence dans le délai réglé. Corps neutre :
     * ni titre, ni client ; émis même terminal regardé.
     */
    MEETING_SOON("Une réunion commence bientôt", "Ouvrez Jarvis pour la voir.", true),
    /**
     * F-285 / SF-285-03 (D5) — le raccourci Teams du poste a déposé une carte à valider dans un sujet. Ni nom ni
     * contenu (D4 de F-153) : le détail est sur le poste (bulle) et dans le sujet (carte).
     */
    TEAMS_AWAITING_VALIDATION("Des messages Teams attendent votre validation",
            "Ouvrez le sujet pour les voir et les envoyer.", true),

    /**
     * F-293 / SF-293-01 (D10) — un process de fond d'au moins 2 minutes est allé au bout. Corps neutre : ni nom de
     * process, ni sujet (D4 de F-153). Soumis à D7 de F-185 : rien si le terminal est regardé.
     */
    PROCESS_DONE("Un travail de fond est terminé", "Ouvrez l'application pour voir le résultat."),

    /** F-293 / SF-293-01 (D10) — un process de fond s'est arrêté en échec ou a été perdu de vue. */
    PROCESS_FAILED("Un travail de fond s'est arrêté", "Ouvrez l'application pour voir pourquoi.");

    private final String title;
    private final String body;
    private final boolean alwaysDelivered;

    PushEvent(String title, String body) {
        this(title, body, false);
    }

    PushEvent(String title, String body, boolean alwaysDelivered) {
        this.title = title;
        this.body = body;
        this.alwaysDelivered = alwaysDelivered;
    }

    /**
     * <b>Critique</b> (D5 de F-185) : ce qui coûte une décision — autorisation, question, rappel. Jamais
     * mis en sourdine, jamais coupé par les heures calmes.
     */
    public boolean critical() {
        return this == AUTHORIZATION_REQUESTED || this == QUESTION_ASKED || this == QUESTION_REMINDER;
    }

    /**
     * <b>Attend une action</b> (F-217 / SF-217-01, D1) : les critiques, plus le plan à approuver et la
     * validation à confirmer. Leur notification reste affichée jusqu'au geste ({@code requireInteraction})
     * et part en urgence haute.
     */
    public boolean requiresAction() {
        return critical() || this == PLAN_AWAITING || this == VALIDATION_AWAITING || this == AUTONOMY_STOPPED
                || this == TEAMS_AWAITING_VALIDATION;
    }

    /** Émis même si le terminal est regardé (D7 ne s'applique pas). */
    public boolean alwaysDelivered() {
        return alwaysDelivered;
    }

    public String title() {
        return title;
    }

    public String body() {
        return body;
    }
}
