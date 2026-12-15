package fr.claudegateway.atelier.journey;

import java.time.OffsetDateTime;
import java.util.UUID;

import org.hibernate.annotations.UuidGenerator;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * <b>Un geste du parcours</b> (F-176) : mode changé, porte qui bloque, plan validé, retour en
 * investigation… Le journal nourrit la mesure (SF-176-06). Jamais de contenu de commande ni de clé :
 * un {@code detail} court et lisible.
 */
@Entity
@Table(name = "subject_journey_events")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class SubjectJourneyEvent {

    /** Le mode du sujet a changé ({@code detail} = qui l'a changé : USER). */
    public static final String MODE_CHANGED = "MODE_CHANGED";

    /** L'agent a proposé le mode guidé (SF-176-02). */
    public static final String GUIDED_PROPOSED = "GUIDED_PROPOSED";

    /** [Passer en guidé] (SF-176-02). */
    public static final String GUIDED_ACCEPTED = "GUIDED_ACCEPTED";

    /** [Rester libre] (SF-176-02). */
    public static final String GUIDED_DECLINED = "GUIDED_DECLINED";

    /** L'agent a posé un plan (SF-176-03). */
    public static final String PLAN_SET = "PLAN_SET";

    /** L'agent a modifié un plan déjà validé : un amendement (SF-176-03/04). */
    public static final String PLAN_AMENDED = "PLAN_AMENDED";

    /** Amendement dans le même objectif, appliqué sans clic (F-222 / SF-222-01). */
    public static final String PLAN_AMENDED_IN_SCOPE = "PLAN_AMENDED_IN_SCOPE";

    /** L'agent a détaillé une étape en sous-étapes ({@code detail} = étape · faites/total) (F-208). */
    public static final String SUB_STEPS_UPDATED = "SUB_STEPS_UPDATED";

    /** L'agent a précisé qui exécute une étape ({@code detail} = étape · acteur) (F-219 / SF-219-06). */
    public static final String STEP_ACTOR_SET = "STEP_ACTOR_SET";

    /**
     * [Valider le plan] (SF-176-03). {@code detail} = chantier · version · canal : {@code clic} ou
     * {@code écrit « citation »} (outil valider_plan) — F-222 / SF-222-04.
     */
    public static final String PLAN_VALIDATED = "PLAN_VALIDATED";

    /** La porte a refusé une modification ({@code detail} = classe · outil, jamais la commande) (SF-176-04). */
    public static final String GATE_BLOCKED = "GATE_BLOCKED";

    /**
     * Un geste demandé par écrit hors du plan de tout chantier, ou transverse (F-274 / SF-274-01) : {@code detail} =
     * « chantier N · objet · écrit « citation » » (un événement par chantier rattaché) ou « aucun chantier · … ».
     */
    public static final String OUT_OF_PLAN = "OUT_OF_PLAN";

    /** Diagnostic posé ({@code detail} = confiance) (SF-176-05). */
    public static final String DIAGNOSIS_PROPOSED = "DIAGNOSIS_PROPOSED";

    /** [Planifier] (SF-176-05). */
    public static final String DIAGNOSIS_CONFIRMED = "DIAGNOSIS_CONFIRMED";

    /** [Continuer l'investigation] (SF-176-05). */
    public static final String DIAGNOSIS_DISMISSED = "DIAGNOSIS_DISMISSED";

    /** Une étape a avancé ({@code detail} = rang · état) (SF-176-05). */
    public static final String STEP_UPDATED = "STEP_UPDATED";

    /** Retour en Investigation ({@code detail} = la raison) (SF-176-05). */
    public static final String REOPENED = "REOPENED";

    /** Toutes les étapes vérifiées : clôture proposée (SF-176-05). */
    public static final String CLOSE_PROPOSED = "CLOSE_PROPOSED";

    /**
     * [Clore le sujet] (SF-176-05). {@code detail} vide pour le clic ; {@code chantier N · écrit « citation »} pour
     * l'outil {@code cloturer_chantier} (F-261 / SF-261-01).
     */
    public static final String CLOSED = "CLOSED";

    /** Un chantier de plus est ouvert à côté des autres (F-206). */
    public static final String CHANTIER_OPENED = "CHANTIER_OPENED";

    /** Le focus passe sur un autre chantier ouvert (F-206). */
    public static final String CHANTIER_FOCUSED = "CHANTIER_FOCUSED";

    /**
     * Un chantier sans geste depuis {@code app.journey.auto-close.days} jours a été fermé par la gateway (F-295 /
     * SF-295-02) : {@code detail} = « chantier N · inactif depuis J j · phase P ».
     */
    public static final String CHANTIER_AUTO_CLOSED = "CHANTIER_AUTO_CLOSED";

    /**
     * Un chantier fermé automatiquement a été rouvert (F-295 / SF-295-02) : {@code detail} = « chantier N · clic » ou
     * « chantier N · écrit « citation » ».
     */
    public static final String CHANTIER_REOPENED = "CHANTIER_REOPENED";

    /**
     * Un départ en autonome est demandé par l'outil {@code lancer_chantier_autonome} (F-271 / SF-271-03) — le détail
     * garde le chantier, le mode et le canal (« dit « oui » » pour un tour né à la voix).
     */
    public static final String AUTONOMY_REQUESTED = "AUTONOMY_REQUESTED";

    @Id
    @GeneratedValue
    @UuidGenerator
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "workspace_id", nullable = false, updatable = false)
    private UUID workspaceId;

    @Column(name = "type", nullable = false, length = 32)
    private String type;

    @Column(name = "mode", length = 16)
    private String mode;

    @Column(name = "phase", length = 16)
    private String phase;

    @Column(name = "detail", length = 300)
    private String detail;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;
}
