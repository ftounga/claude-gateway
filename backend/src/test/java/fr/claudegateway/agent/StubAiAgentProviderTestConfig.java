package fr.claudegateway.agent;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * F-287 / SF-287-01 — le fournisseur d'agent de test, déclaré UNE fois pour toutes les classes qui n'en
 * attendent que la présence.
 *
 * <p>Neuf classes d'intégration de l'Atelier déclaraient chacune une classe imbriquée {@code StubConfig}
 * strictement identique. Pour Spring Test, une classe imbriquée différente = une configuration différente =
 * un contexte applicatif COMPLET de plus, démarré et gardé en mémoire par chaque JVM de test. En l'important
 * ({@code @Import(StubAiAgentProviderTestConfig.class)}), ces classes partagent un seul contexte, sans rien
 * changer à ce qu'elles vérifient : le bean est le même, et aucune ne le pilote.
 *
 * <p>Une classe qui PILOTE le stub (réponses scriptées) garde sa propre configuration, ou le réinitialise dans
 * son {@code @BeforeEach} : un contexte partagé est partagé aussi par son état.
 */
@TestConfiguration(proxyBeanMethods = false)
public class StubAiAgentProviderTestConfig {

    @Bean
    @Primary
    StubAiAgentProvider stubAiAgentProvider() {
        return new StubAiAgentProvider();
    }
}
