package fr.claudegateway.teamsuia;

import java.util.List;
import java.util.UUID;

/**
 * La <b>carte Teams</b> d'un message du fil (F-285 / SF-285-01, rendu SF-285-02) : les messages Teams que ce message a
 * envoyés, en lecture seule. Pur rendu — l'agent a reçu {@code block}, le texte de F-283.
 *
 * @param origin   {@code SUJET} (bouton du sujet) ou {@code RACCOURCI} (raccourci du poste)
 * @param newCount messages envoyés
 * @param deposits chemins des captures jointes
 */
public record TeamsUiaCard(UUID id, String title, String origin, int newCount, boolean includeAll,
        List<TeamsUiaCollectService.PreviewMessage> messages, String block, List<String> deposits,
        String imageNotice) {
}
