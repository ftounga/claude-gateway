package fr.claudegateway.privatemode;

import java.util.UUID;

import org.springframework.stereotype.Component;

import fr.claudegateway.account.AccountDataPurger;

/**
 * Efface les appareils, les notes « vu sans badge » et les liens d'ajout d'un compte supprimé (F-289). La clé étrangère
 * {@code ON DELETE CASCADE} le ferait aussi : la purge nommée rend l'effacement explicite et testable.
 */
@Component
public class PrivateModeAccountPurger implements AccountDataPurger {

    private final ApprovedDeviceRepository devices;
    private final UnbadgedSightingRepository sightings;
    private final DeviceEnrollmentLinkRepository links;

    public PrivateModeAccountPurger(ApprovedDeviceRepository devices, UnbadgedSightingRepository sightings,
            DeviceEnrollmentLinkRepository links) {
        this.devices = devices;
        this.sightings = sightings;
        this.links = links;
    }

    @Override
    public void purgeUser(UUID userId) {
        links.deleteByUserId(userId);
        sightings.deleteByUserId(userId);
        devices.deleteByUserId(userId);
    }
}
