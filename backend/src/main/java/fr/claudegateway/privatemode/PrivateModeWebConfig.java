package fr.claudegateway.privatemode;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import fr.claudegateway.auth.CurrentUser;

/** Branche la note des appareils vus sans badge (F-289 / SF-289-01) sur toutes les routes MVC sauf le badgeage. */
@Configuration
public class PrivateModeWebConfig implements WebMvcConfigurer {

    private final DeviceBadgeService service;
    private final CurrentUser currentUser;

    public PrivateModeWebConfig(DeviceBadgeService service, CurrentUser currentUser) {
        this.service = service;
        this.currentUser = currentUser;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new UnbadgedSightingInterceptor(service, currentUser))
                .excludePathPatterns("/devices/badge");
    }
}
