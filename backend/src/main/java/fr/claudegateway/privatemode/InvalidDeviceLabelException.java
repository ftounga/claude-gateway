package fr.claudegateway.privatemode;

/** Libellé d'appareil vide ou trop long (400). */
public class InvalidDeviceLabelException extends RuntimeException {

    public InvalidDeviceLabelException() {
        super("Le nom de l'appareil doit compter de 1 à 60 caractères.");
    }
}
