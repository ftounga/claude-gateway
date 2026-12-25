package fr.claudegateway.atelier.decisions;

import java.util.UUID;

import org.springframework.stereotype.Component;

import fr.claudegateway.account.AccountDataPurger;

/** Les notes de décision suivent le compte à sa suppression (F-311 / SF-311-01). */
@Component
public class DecisionNotesPurger implements AccountDataPurger {

    private final DecisionNoteRepository notes;

    public DecisionNotesPurger(DecisionNoteRepository notes) {
        this.notes = notes;
    }

    @Override
    public void purgeUser(UUID userId) {
        notes.purgeUser(userId);
    }
}
