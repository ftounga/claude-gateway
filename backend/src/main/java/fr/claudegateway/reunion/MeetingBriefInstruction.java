package fr.claudegateway.reunion;

/**
 * <b>La consigne de la fiche réunion</b> (F-306 / SF-306-01, cadrage D1 et D4) — celle de la routine « Fiche réunion ».
 * Fixe : la même chaque jour, pour chaque sujet. Le tour qui la reçoit est un tour ordinaire du terminal du sujet
 * (même modèle, même effort, mêmes outils qu'au clavier) : la justesse vient de ce qu'il sait lire.
 */
public final class MeetingBriefInstruction {

    /** Le nom de la routine, qui sert aussi à la retrouver. */
    public static final String ROUTINE_NAME = "Fiche réunion";

    /** La consigne (≤ 4 000 caractères, limite d'une consigne de routine). */
    public static final String TEXT = """
            Prépare la fiche réunion de ce sujet pour aujourd'hui : une page que je lirai avant et pendant mes \
            réunions pour répondre vite, sur mon téléphone.

            Lis d'abord ce qui fait foi : STATE.md, PLAN-ACTION.md, le fil récent du sujet, les attentes ouvertes, et \
            les sources vivantes que tu sais consulter (tickets, mails, messages) quand elles sont accessibles. Un fait \
            vivant (statut d'un ticket, chiffre, échéance) se vérifie à sa source plutôt que de le recopier d'une note \
            ancienne.

            Règles :
            - chaque fait finit par sa date et sa source entre parenthèses, par exemple (18/12, ticket LDIC-325) ; un \
            fait sans date sûre porte « date inconnue » ;
            - n'invente rien : ce que tu ne sais pas, ou ce que tu n'as pas pu vérifier, va dans « Ce que la fiche ne \
            sait pas » ;
            - questions probables : celles qu'un client, un manager ou un collègue poserait aujourd'hui sur ce sujet, \
            chacune avec une réponse courte et datée ;
            - court : 6 000 caractères au plus, phrases brèves, chiffres exacts ;
            - n'envoie aucun message et ne modifie aucun fichier : cette routine lit et résume seulement.

            Termine ta réponse par la fiche, dans un bloc ```fiche-reunion, exactement dans cette forme :

            ```fiche-reunion
            # <nom du sujet> — fiche du JJ/MM/AAAA HH:mm
            ## État
            - … (JJ/MM, source)
            ## Chiffres clés
            - … (JJ/MM, source)
            ## Décisions
            - JJ/MM — … (source)
            ## Questions probables
            - Q : …
              R : … (JJ/MM, source)
            ## Ce que la fiche ne sait pas
            - …
            ```""";

    private MeetingBriefInstruction() {
    }
}
