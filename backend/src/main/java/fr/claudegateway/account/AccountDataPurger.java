package fr.claudegateway.account;

import java.util.UUID;

/**
 * F-288 / SF-288-02 — la purge des données d'un compte qui appartiennent à un module extrait du noyau (Jarvis
 * d'abord). {@link AccountService} l'appelle à la suppression du compte, dans la même transaction et au même
 * moment qu'avant l'inversion ; le noyau ne connaît plus les dépôts du module.
 */
public interface AccountDataPurger {

    /** Efface physiquement les données de ce compte. Jamais celles d'un autre ({@code user_id} obligatoire). */
    void purgeUser(UUID userId);
}
