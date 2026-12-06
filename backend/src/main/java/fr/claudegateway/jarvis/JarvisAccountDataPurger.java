package fr.claudegateway.jarvis;

import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import fr.claudegateway.account.AccountDataPurger;
import fr.claudegateway.jarvis.audition.JarvisVoiceChoiceRepository;
import fr.claudegateway.jarvis.budget.JarvisBudgetRepository;
import fr.claudegateway.jarvis.calendar.JarvisCalendarFeedService;
import fr.claudegateway.jarvis.capture.JarvisCaptureService;
import fr.claudegateway.jarvis.mail.JarvisMailAccountService;
import fr.claudegateway.jarvis.portrait.JarvisPortraitService;
import fr.claudegateway.jarvis.preferences.JarvisPreferenceRepository;

/**
 * F-288 / SF-288-02 — les purges nommées de Jarvis à la suppression d'un compte, déplacées telles quelles depuis
 * {@code AccountService} (même ordre, mêmes conditions, chaque dépendance restant optionnelle).
 */
@Component
public class JarvisAccountDataPurger implements AccountDataPurger {

    private JarvisVoiceChoiceRepository voiceChoices;
    private JarvisPreferenceRepository preferences;
    private JarvisBudgetRepository budgets;
    private JarvisPortraitService portraits;
    private JarvisMailAccountService mailAccounts;
    private JarvisCalendarFeedService calendarFeeds;
    private JarvisCaptureService captures;

    /** La voix de Jarvis choisie à l'audition (F-233 / SF-233-07). */
    @Autowired(required = false)
    public void setVoiceChoices(JarvisVoiceChoiceRepository repository) {
        this.voiceChoices = repository;
    }

    /** Les préférences de Jarvis (F-235 / SF-235-09). */
    @Autowired(required = false)
    public void setPreferences(JarvisPreferenceRepository repository) {
        this.preferences = repository;
    }

    /** Le plafond de Jarvis (F-244 / SF-244-03). */
    @Autowired(required = false)
    public void setBudgets(JarvisBudgetRepository repository) {
        this.budgets = repository;
    }

    /** Le portrait de Jarvis et ses souvenirs (F-241 / SF-241-01). */
    @Autowired(required = false)
    public void setPortraits(JarvisPortraitService service) {
        this.portraits = service;
    }

    /** Les boîtes mail de Jarvis et ce qui en dépend (F-242). */
    @Autowired(required = false)
    public void setMailAccounts(JarvisMailAccountService service) {
        this.mailAccounts = service;
    }

    /** Les agendas de Jarvis et leurs occurrences en cache (F-243). */
    @Autowired(required = false)
    public void setCalendarFeeds(JarvisCalendarFeedService service) {
        this.calendarFeeds = service;
    }

    /** Les captures d'énoncés de Jarvis (F-239 / SF-239-03). */
    @Autowired(required = false)
    public void setCaptures(JarvisCaptureService service) {
        this.captures = service;
    }

    @Override
    public void purgeUser(UUID userId) {
        // La voix de Jarvis choisie à l'audition (F-233 / SF-233-07).
        if (voiceChoices != null) {
            voiceChoices.deleteByUser(userId);
        }
        // Les préférences de Jarvis (F-235 / SF-235-09).
        if (preferences != null) {
            preferences.deleteByUser(userId);
        }
        // Le plafond de Jarvis (F-244 / SF-244-03) : clé = user_id.
        if (budgets != null && budgets.existsById(userId)) {
            budgets.deleteById(userId);
        }
        // Le portrait de Jarvis, ses souvenirs et (SF-241-04) son journal des allusions (F-241) : physique.
        if (portraits != null) {
            portraits.purgeUser(userId);
        }
        // Les boîtes mail de Jarvis, leurs courriers en cache et leurs actions (F-242) : physique.
        if (mailAccounts != null) {
            mailAccounts.purgeUser(userId);
        }
        // Les agendas de Jarvis et leurs occurrences en cache (F-243) : physique.
        if (calendarFeeds != null) {
            calendarFeeds.purgeUser(userId);
        }
        // Les captures d'énoncés de Jarvis (F-239 / SF-239-03) : objets puis lignes.
        if (captures != null) {
            captures.purgeUser(userId);
        }
    }
}
