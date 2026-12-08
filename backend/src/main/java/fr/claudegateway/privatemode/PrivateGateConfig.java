package fr.claudegateway.privatemode;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * Branche la garde du mode privé (F-289 / SF-289-02) sur tout le conteneur, AVANT {@code springSecurityFilterChain}
 * (ordre -100) : aucune chaîne de sécurité, aucun contrôleur, aucune page d'erreur ne répond à un visiteur sans badge.
 */
@Configuration
@EnableConfigurationProperties(PrivateModeProperties.class)
public class PrivateGateConfig {

    /** Juste après les filtres d'encodage, bien avant Spring Security. */
    static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 10;

    @Bean
    public FilterRegistrationBean<PrivateGateFilter> privateGateFilter(PrivateModeService mode,
            DeviceBadgeService badges) {
        FilterRegistrationBean<PrivateGateFilter> registration =
                new FilterRegistrationBean<>(new PrivateGateFilter(mode, badges));
        registration.setName("privateGateFilter");
        registration.addUrlPatterns("/*");
        registration.setOrder(ORDER);
        return registration;
    }
}
