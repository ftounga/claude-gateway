package fr.claudegateway.privatemode;

/** F-289 — comment un appareil a reçu son badge. */
public enum DeviceOrigin {
    /** Pré-badgeage silencieux : une session existante au chargement de l'application (SF-289-01). */
    PREBADGE,
    /** L'appareil d'où le mode privé a été activé, badgé dans le même geste (SF-289-02). */
    ACTIVATION,
    /** Lien d'ajout à usage unique (SF-289-03). */
    LINK,
    /** Code de secours (SF-289-03). */
    RECOVERY
}
