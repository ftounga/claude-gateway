package fr.claudegateway.atelier.journey;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** F-218 / SF-218-01 : le guide du parcours dit que le plan validé vaut feu vert, étapes EXTERNE comprises. */
class JourneyToolCatalogGuideTest {

    @Test
    void theValidatedPlanIsAGreenLightForExternalSteps() {
        assertThat(JourneyToolCatalog.GUIDE).contains("Le plan validé VAUT FEU VERT");
        // F-222 / SF-222-01 : un amendement dans l'objectif passe sans clic ; un « go » écrit valide le plan.
        assertThat(JourneyToolCatalog.GUIDE).contains("same_objective=true — l'amendement s'applique SANS CLIC")
                .contains("Dans le doute, c'est un changement d'objectif").contains("alors valider_plan")
                .doesNotContain("il repasse par la validation de l'utilisateur. Le plan validé");
        assertThat(JourneyToolCatalog.NAMES).contains(JourneyToolCatalog.VALIDATE_PLAN);
        assertThat(JourneyToolCatalog.GUIDE).contains("EXTERNE comprise (push, merge, apply, envoi), sans redemander");
        // La validation du plan elle-même (F-176) est gardée.
        assertThat(JourneyToolCatalog.GUIDE).contains("L'utilisateur valide le PREMIER plan d'un chantier d'un clic");
        // F-222 / SF-222-04 : version et mots exacts, jamais en autonome ; l'externe ne passe pas sans clic ; sommeil.
        assertThat(JourneyToolCatalog.GUIDE).contains("la version (vN) et ses mots EXACTS de ce tour")
                // F-290 / SF-290-01 : le go écrit avant le premier plan le valide ; un amendement exige un go d'après.
                .contains("vaut validation du premier plan : pose-le, valide-le aussitôt avec ses mots")
                .contains("ne se valide que par un clic ou un go écrit APRÈS lui")
                .contains("jamais dans une course autonome ni une routine")
                .contains("Une étape EXTERNE ajoutée ou modifiée n'entre jamais sans clic")
                .contains("EN SOMMEIL : un chantier en Exécution sans aucun geste depuis 3 jours")
                .contains("si son PREMIER argument est un verbe de lecture");
        assertThat(JourneyToolCatalog.validatePlanDefinition().inputSchema().toString()).contains("version");
    }

    @Test
    void writtenCloseOfAVerifiedChantier() {
        // F-261 / SF-261-01 : « tu peux clore » écrit → cloturer_chantier, mots exacts, jamais d'initiative.
        assertThat(JourneyToolCatalog.GUIDE).contains("alors cloturer_chantier avec le chantier et ses mots EXACTS de ce "
                + "tour ; jamais de ta propre initiative ni dans une course autonome");
        assertThat(JourneyToolCatalog.NAMES).contains(JourneyToolCatalog.CLOSE_CHANTIER);
        assertThat(JourneyToolCatalog.closeChantierDefinition().inputSchema().toString())
                .contains("chantier", "user_words");
        assertThat(JourneyToolCatalog.closeChantierDefinition().inputSchema().get("required"))
                .isEqualTo(java.util.List.of("chantier", "user_words"));
    }

    @Test
    void outOfPlanCorridorAndHonestStop() {
        // F-274 / SF-274-01 : une demande explicite hors de tout plan, ou transverse, se fait ici, sans renvoi.
        assertThat(JourneyToolCatalog.GUIDE).contains("HORS CHANTIER : une demande EXPLICITE de l'utilisateur")
                .contains("appelle d'abord geste_hors_chantier")
                .contains("Ne renvoie JAMAIS l'utilisateur vers un autre fil").contains("avec chantier: N")
                .contains("ARRÊT : si tu ne fais pas ce qui est demandé, c'est TA décision")
                .contains("N'écris jamais que le tour « s'est terminé »");
        // L'amendement reste la règle pour ce que l'agent décide seul.
        assertThat(JourneyToolCatalog.GUIDE).contains("Une modification hors plan que tu décides est un AMENDEMENT");
        assertThat(JourneyToolCatalog.NAMES).contains(JourneyToolCatalog.OUT_OF_PLAN);
        assertThat(JourneyToolCatalog.outOfPlanDefinition().inputSchema().get("required"))
                .isEqualTo(java.util.List.of("user_words", "objet"));
    }

    @Test
    void directWorkByDefaultChantierOnDemand() {
        // F-295 / SF-295-01 : plus de qualification ni de cérémonie pour une demande courante ; un chantier ne se
        // propose que pour un travail LONG ou RISQUE ; une demande explicite l'ouvre ; la rigueur reste.
        assertThat(JourneyToolCatalog.GUIDE).doesNotContain("QUALIFIER").doesNotContain("qualifie la demande")
                .contains("PAR DÉFAUT, TRAVAILLE DIRECTEMENT")
                .contains("avec la même rigueur (lire avant de conclure, vérifier ce que tu as fait, preuve à l'appui)")
                .contains("LONG (un travail qui s'étale sur plusieurs jours ou plusieurs sessions)")
                .contains("RISQUE (prod, suppression, envoi externe, geste irréversible)")
                .contains("sans lui, la gateway refuse la proposition")
                .contains("le chantier s'ouvre sans clic, quel que soit le motif")
                .contains("Un chantier DE PLUS suit la même règle");
        String schema = JourneyToolCatalog.proposeGuidedDefinition().inputSchema().toString();
        assertThat(schema).contains("motif").contains("LONG").contains("RISQUE");
        assertThat(JourneyToolCatalog.proposeGuidedDefinition().description()).contains("SEULEMENT pour un travail LONG")
                .doesNotContain("incident, changement d'infra, plusieurs étapes");
        // Préfixe stable : la consigne ne contient aucune date ni aucun identifiant.
        assertThat(JourneyToolCatalog.GUIDE).doesNotContainPattern("\\d{4}-\\d{2}-\\d{2}");
    }

    @Test
    void autoCloseAndWrittenReopen() {
        // F-295 / SF-295-02 : 14 jours sans geste → fermé par la gateway, sans perte ; rouvert d'un clic ou par écrit.
        assertThat(JourneyToolCatalog.GUIDE).contains("FERMETURE AUTOMATIQUE : un chantier ouvert sans aucun geste")
                .contains("depuis 14 jours est fermé par la gateway, journalisé, sans rien perdre")
                .contains("alors rouvrir_chantier avec le chantier et ses mots EXACTS de ce tour")
                .doesNotContain("jamais de clôture en silence");
        assertThat(JourneyToolCatalog.GUIDE).contains(String.valueOf(SubjectJourneyChantier.AUTO_CLOSE_DAYS) + " jours");
        assertThat(JourneyToolCatalog.NAMES).contains(JourneyToolCatalog.REOPEN_CHANTIER);
        assertThat(JourneyToolCatalog.reopenChantierDefinition().inputSchema().get("required"))
                .isEqualTo(java.util.List.of("chantier", "user_words"));
    }

    @Test
    void readPlanOfAnotherChantier() {
        // F-274 / SF-274-02 : le plan d'un autre chantier se lit pour l'amender, sans le recopier de mémoire.
        assertThat(JourneyToolCatalog.GUIDE).contains("complet se lit avec lire_plan_chantier, pour l'amender");
        assertThat(JourneyToolCatalog.NAMES).contains(JourneyToolCatalog.READ_PLAN);
        assertThat(JourneyToolCatalog.readPlanDefinition().inputSchema().get("required"))
                .isEqualTo(java.util.List.of("chantier"));
    }
}
