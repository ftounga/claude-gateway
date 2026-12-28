package fr.claudegateway.reunion;

import java.util.UUID;

import org.springframework.stereotype.Component;

import fr.claudegateway.account.AccountDataPurger;

/** Efface les fiches réunion d'un compte supprimé (F-306 / SF-306-01). */
@Component
public class ReunionAccountPurger implements AccountDataPurger {

    private final MeetingBriefRepository briefs;

    public ReunionAccountPurger(MeetingBriefRepository briefs) {
        this.briefs = briefs;
    }

    @Override
    public void purgeUser(UUID userId) {
        briefs.deleteByUserId(userId);
    }
}
