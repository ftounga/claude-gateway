package fr.claudegateway.runner;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Chaîne de sécurité <b>dédiée au runner</b> (F-38 / SF-38-01, décision D9). Ordonnée avant la
 * chaîne principale et restreinte à {@code /runner/**} via {@code securityMatcher} : un jeton runner
 * (ou son code d'appairage) ne peut jamais authentifier un endpoint utilisateur, et la chaîne
 * principale reste strictement inchangée.
 *
 * <p>Deux entrées : {@code POST /runner/pair} (SF-38-01, authentifié par le code d'appairage porté
 * dans le corps) et le handshake WebSocket {@code GET /runner/ws} (SF-38-02, authentifié par le jeton
 * runner dans {@code RunnerHandshakeInterceptor}), plus le téléchargement du binaire runner
 * {@code GET /runner/download} (SF-38-03, client public sans secret), et le <b>repli long-polling</b>
 * {@code POST /runner/poll|send|disconnect} (SF-38-09, authentifié par l'en-tête
 * {@code X-Runner-Token} directement dans {@code RunnerPollController}), et enfin le <b>relais local
 * {@code px}</b> {@code GET /runner/relay/*} (F-59 / SF-59-01 — un binaire tiers public et sa notice
 * de licence, servis pour l'utilisateur dont le poste n'atteint pas GitHub). Toutes sont
 * {@code permitAll} au niveau de la chaîne (l'authentification réelle est faite en aval) ; tout le
 * reste est refusé. Stateless, CSRF désactivé (API non navigateur, pas de cookie de session).</p>
 */
@Configuration
public class RunnerSecurityConfig {

    @Bean
    @Order(1)
    public SecurityFilterChain runnerSecurityFilterChain(HttpSecurity http) throws Exception {
        http
                .securityMatcher("/runner/**")
                .csrf(csrf -> csrf.disable())
                .cors(Customizer.withDefaults())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.OPTIONS, "/runner/**").permitAll()
                        // L'appairage s'authentifie par le code porté dans le corps, pas par un JWT.
                        .requestMatchers(HttpMethod.POST, "/runner/pair").permitAll()
                        // Le handshake WS (SF-38-02) est authentifié par le jeton runner dans
                        // RunnerHandshakeInterceptor (query param ou sous-protocole), pas ici.
                        .requestMatchers(HttpMethod.GET, "/runner/ws").permitAll()
                        // Téléchargement du binaire runner (SF-38-03) : client public, sans secret.
                        .requestMatchers(HttpMethod.GET, "/runner/download").permitAll()
                        // Paquet autonome Windows (F-44 / SF-44-02) : même nature que le jar
                        // — un client public, sans jeton ni secret. L'appairage vient après.
                        .requestMatchers(HttpMethod.GET, "/runner/download/windows").permitAll()
                        // Paquets autonomes macOS (F-44 / SF-44-03), Apple Silicon et Intel : même
                        // nature encore — un client public. Déclarés un par un plutôt qu'en
                        // `/runner/download/**` : une autorisation par joker couvrirait d'avance
                        // toute route future de ce préfixe, y compris celle qui ne devrait pas
                        // l'être.
                        .requestMatchers(HttpMethod.GET, "/runner/download/macos-aarch64").permitAll()
                        .requestMatchers(HttpMethod.GET, "/runner/download/macos-x64").permitAll()
                        .requestMatchers(HttpMethod.GET, "/runner/download/formats").permitAll()
                        // Compagnon Android de Jarvis (F-232 / SF-232-02) : même nature — un client
                        // public, sans jeton ni secret, servi seulement si sa signature est la bonne.
                        .requestMatchers(HttpMethod.GET, "/runner/download/android").permitAll()
                        .requestMatchers(HttpMethod.GET, "/runner/download/android/version").permitAll()
                        // Annonces téléphone verrouillé du compagnon (F-232 / SF-232-03) : l'appairage
                        // s'authentifie par le code porté dans le corps ; la relève par le JETON DÉDIÉ du
                        // compagnon (en-tête X-Jarvis-Token), vérifié PAR LE CONTRÔLEUR
                        // (JarvisCompanionDeviceController), rien dans le SecurityContext (D9). Déclarées
                        // une par une, jamais `/runner/jarvis/**` : ce jeton n'ouvre que ces deux routes.
                        .requestMatchers(HttpMethod.POST, "/runner/jarvis/pair").permitAll()
                        .requestMatchers(HttpMethod.GET, "/runner/jarvis/announcements").permitAll()
                        // F-232 / SF-232-05 : la session courte de l'écran Jarvis du compagnon, contre le MÊME jeton
                        // dédié vérifié PAR LE CONTRÔLEUR. Elle rend un JWT à portée « jarvis-compagnon », borné par
                        // le filtre de la chaîne principale à la liste fermée JarvisCompanionScope.
                        .requestMatchers(HttpMethod.POST, "/runner/jarvis/session").permitAll()
                        // Mise à jour du runner (F-111 / SF-111-03) : manifeste, jar signé, empreinte et
                        // signature. Même nature que le téléchargement — un client public ; ce qui
                        // protège est la signature Ed25519 vérifiée PAR LE RUNNER avec sa clé embarquée,
                        // pas l'accès. Déclarées une par une : le seul joker est la version.
                        .requestMatchers(HttpMethod.GET, "/runner/update/manifest").permitAll()
                        .requestMatchers(HttpMethod.GET, "/runner/update/*").permitAll()
                        .requestMatchers(HttpMethod.GET, "/runner/update/*/sha256").permitAll()
                        .requestMatchers(HttpMethod.GET, "/runner/update/*/signature").permitAll()
                        // Relais local `px` servi par la gateway (F-59 / SF-59-01) : même nature
                        // encore — un binaire tiers public, sans jeton ni secret. Et l'exiger
                        // authentifié manquerait la cible : celui qui en a besoin est justement
                        // celui dont le poste ne sort pas. Déclarées une par une, comme au-dessus.
                        .requestMatchers(HttpMethod.GET, "/runner/relay/windows").permitAll()
                        .requestMatchers(HttpMethod.GET, "/runner/relay/macos-aarch64").permitAll()
                        .requestMatchers(HttpMethod.GET, "/runner/relay/linux-x64").permitAll()
                        // La notice MIT : servie AVEC les archives, c'est la condition de leur
                        // redistribution — donc aussi publique qu'elles.
                        .requestMatchers(HttpMethod.GET, "/runner/relay/license").permitAll()
                        .requestMatchers(HttpMethod.GET, "/runner/relay/formats").permitAll()
                        // Repli long-polling (SF-38-09) : le jeton runner voyage dans l'en-tête
                        // X-Runner-Token et est vérifié PAR LE CONTRÔLEUR (RunnerPollController) —
                        // aucun filtre HTTP ne sait lire un jeton runner, et rien n'est posé dans le
                        // SecurityContext (D9). Sans ces trois entrées, le denyAll final les refuse.
                        .requestMatchers(HttpMethod.POST, "/runner/poll").permitAll()
                        .requestMatchers(HttpMethod.POST, "/runner/send").permitAll()
                        .requestMatchers(HttpMethod.POST, "/runner/disconnect").permitAll()
                        // F-247 / SF-247-09 : le relevé de départ — même nature que /runner/disconnect (jeton
                        // X-Runner-Token vérifié PAR LE CONTRÔLEUR, rien dans le SecurityContext, D9).
                        .requestMatchers(HttpMethod.POST, "/runner/departure").permitAll()
                        // F-249 / SF-249-01 : le dépôt d'un mail Outlook — même nature (jeton X-Runner-Token vérifié
                        // PAR LE CONTRÔLEUR ClientMailDepositController, rien dans le SecurityContext, D9).
                        .requestMatchers(HttpMethod.POST, "/runner/mail-deposit").permitAll()
                        // F-293 / SF-293-01 : l'instantané des process de fond du poste — même nature (jeton
                        // X-Runner-Token vérifié PAR LE CONTRÔLEUR RunnerProcessController, rien dans le
                        // SecurityContext, D9). Déclarée seule, jamais par joker.
                        .requestMatchers(HttpMethod.POST, "/runner/processes").permitAll()
                        // F-283 / SF-283-04 : le raccourci Teams du poste — lire son réglage, signaler un appui.
                        // Même nature (jeton X-Runner-Token vérifié PAR LE CONTRÔLEUR
                        // RunnerTeamsUiaHotkeyController, rien dans le SecurityContext, D9).
                        .requestMatchers(HttpMethod.GET, "/runner/teams-uia/hotkey").permitAll()
                        .requestMatchers(HttpMethod.POST, "/runner/teams-uia/hotkey").permitAll()
                        // F-285 / SF-285-03 : « Valider » dans la bulle du poste — même nature, chemin exact.
                        .requestMatchers(HttpMethod.POST, "/runner/teams-uia/collections/*/validate").permitAll()
                        // Remontée des captures de réunion (F-90 / SF-90-03) : même nature que les
                        // trois entrées ci-dessus — le jeton runner voyage dans X-Runner-Token et
                        // est vérifié PAR LE CONTRÔLEUR (RunnerTeamsMomentController), qui ne pose
                        // rien dans le SecurityContext (D9). Déclarée UNE PAR UNE, jamais par
                        // joker : une autorisation `/runner/teams/**` couvrirait d'avance toute
                        // route future de ce préfixe, y compris celle qui ne devrait pas l'être.
                        .requestMatchers(HttpMethod.POST, "/runner/teams/moments").permitAll()
                        // Remontée de l'audio d'une réunion (F-128 / SF-128-02) : même nature que les
                        // moments — jeton X-Runner-Token vérifié PAR LE CONTRÔLEUR
                        // (RunnerMeetingAudioController), rien dans le SecurityContext (D9). Le seul
                        // joker est l'identifiant de la réunion.
                        .requestMatchers(HttpMethod.POST, "/runner/teams/meetings/*/audio").permitAll()
                        // Remontée des images clés d'une réunion (F-128 / SF-128-03) : même nature —
                        // jeton X-Runner-Token vérifié PAR LE CONTRÔLEUR (RunnerMeetingImageController).
                        .requestMatchers(HttpMethod.POST, "/runner/teams/meetings/*/images").permitAll()
                        // Remontée du TEXTE d'un enregistrement déposé (F-147 / SF-147-02) : même nature
                        // encore — jeton X-Runner-Token vérifié PAR LE CONTRÔLEUR
                        // (RunnerRecordingTranscriptController). Déclarée une par une, comme les autres :
                        // le seul joker reste l'identifiant de la réunion.
                        .requestMatchers(HttpMethod.POST, "/runner/teams/meetings/*/local-transcript").permitAll()
                        // Synchro du soir du Radar (F-100 / SF-100-02) : battement et fin, même nature
                        // que les captures — jeton X-Runner-Token vérifié PAR LE CONTRÔLEUR
                        // (RunnerRadarSyncController), rien dans le SecurityContext (D9). Déclarées une
                        // par une : le seul joker est l'identifiant de synchro, jamais le préfixe.
                        .requestMatchers(HttpMethod.POST, "/runner/radar/syncs/*/progress").permitAll()
                        .requestMatchers(HttpMethod.POST, "/runner/radar/syncs/*/finish").permitAll()
                        // Les lots de la collecte (SF-100-03) : même garde, même déclaration.
                        .requestMatchers(HttpMethod.POST, "/runner/radar/syncs/*/batches").permitAll()
                        // Instantané de mise en service de la Vigie (F-122 / SF-122-02) : même nature
                        // que les entrées ci-dessus — jeton X-Runner-Token vérifié PAR LE CONTRÔLEUR
                        // (RunnerVigieReadinessController), rien dans le SecurityContext (D9).
                        // Déclarée explicitement, jamais par joker sur `/runner/vigie/**`.
                        .requestMatchers(HttpMethod.POST, "/runner/vigie/readiness").permitAll()
                        // Transcription d'un audio déposé (F-309 / SF-309-01) : même nature — jeton
                        // X-Runner-Token vérifié PAR LE CONTRÔLEUR (RunnerTranscriptionController),
                        // rien dans le SecurityContext (D9). Déclarée nommément.
                        .requestMatchers(HttpMethod.POST, "/runner/transcription").permitAll()
                        // Chaîne vidéo servie par le portail (F-215 / SF-215-06) : manifeste, signature et
                        // paquets. Jeton X-Runner-Token vérifié PAR LE CONTRÔLEUR (VideoToolchainController),
                        // rien dans le SecurityContext (D9). Déclarées une par une : le seul joker est la
                        // version ; les quatre plateformes sont nommées, jamais `/runner/toolchain/**`.
                        .requestMatchers(HttpMethod.GET, "/runner/toolchain/video/*/manifest").permitAll()
                        .requestMatchers(HttpMethod.GET, "/runner/toolchain/video/*/signature").permitAll()
                        .requestMatchers(HttpMethod.GET, "/runner/toolchain/video/*/darwin-arm64").permitAll()
                        .requestMatchers(HttpMethod.GET, "/runner/toolchain/video/*/darwin-x64").permitAll()
                        .requestMatchers(HttpMethod.GET, "/runner/toolchain/video/*/linux-x64").permitAll()
                        .requestMatchers(HttpMethod.GET, "/runner/toolchain/video/*/win-x64").permitAll()
                        .anyRequest().denyAll());
        return http.build();
    }
}
