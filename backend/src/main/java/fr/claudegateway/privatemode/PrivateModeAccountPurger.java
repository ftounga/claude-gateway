package fr.claudegateway.privatemode;

import java.util.UUID;

import org.springframework.stereotype.Component;

import fr.claudegateway.account.AccountDataPurger;

/**
 * Efface les appareils et les notes « vu sans badge » d'un compte supprimé (F-289). La clé étrangère
 * {@code ON DELETE CASCADE} le ferait aussi : la purge nommée rend l'effacement explicite et testable.
 */
@Component
public class PrivateModeAccountPurger implements AccountDataPurger {

    private final ApprovedDeviceRepository devices;
    private final UnbadgedSightingRepository sightings;

    public PrivateModeAccountPurger(ApprovedDeviceRepository devices, UnbadgedSightingRepository sightings) {
        this.devices = devices;
        this.sightings = sightings;
    }

    @Override
    public void purgeUser(UUID userId) {
        sightings.deleteByUserId(userId);
        devices.deleteByUserId(userId);
    }
}
