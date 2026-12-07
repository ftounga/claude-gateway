package fr.claudegateway.stt;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import fr.claudegateway.stt.stream.JarvisSttStreamProperties;
import fr.claudegateway.stt.utterance.JarvisUtteranceProperties;

/**
 * F-288 / SF-288-02 — les réglages des fournisseurs de transcription ElevenLabs (flux et énoncé), enregistrés par le
 * NOYAU qui porte ces fournisseurs. Ils l'étaient par {@code JarvisConfig} : le noyau dépendait alors de Jarvis pour
 * démarrer. Mêmes préfixes ({@code app.jarvis.stt-stream}, {@code app.jarvis.utterance}), même configuration.
 */
@Configuration
@EnableConfigurationProperties({ JarvisSttStreamProperties.class, JarvisUtteranceProperties.class })
public class ElevenLabsSttConfig {
}
