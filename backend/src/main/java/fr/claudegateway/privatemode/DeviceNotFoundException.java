package fr.claudegateway.privatemode;

/** Appareil inconnu, retiré, ou d'un autre compte — indistinguables (404). */
public class DeviceNotFoundException extends RuntimeException {

    public DeviceNotFoundException() {
        super("Appareil introuvable.");
    }
}
