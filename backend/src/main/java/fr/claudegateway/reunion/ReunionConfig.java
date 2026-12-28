package fr.claudegateway.reunion;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Branche les réglages du mode réunion (F-306). */
@Configuration
@EnableConfigurationProperties(ReunionProperties.class)
public class ReunionConfig {
}
