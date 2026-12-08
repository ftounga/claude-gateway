package fr.claudegateway.privatemode;

/** Activation refusée : la coupure d'urgence {@code APP_PRIVATE_MODE_FORCE_OFF} est posée (409). */
public class PrivateModeForcedOffException extends RuntimeException {

    public PrivateModeForcedOffException() {
        super("Le mode privé est coupé depuis le cluster (APP_PRIVATE_MODE_FORCE_OFF) : retirez la coupure pour l'activer.");
    }
}
