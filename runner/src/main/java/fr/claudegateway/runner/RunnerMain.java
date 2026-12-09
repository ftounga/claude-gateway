package fr.claudegateway.runner;

import java.net.ProxySelector;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Point d'entrée du runner (F-38 / SF-38-03). Orchestration : résolution de la configuration, du
 * proxy et du truststore (via la JVM), appairage ou réutilisation du jeton stocké, ouverture de la
 * connexion sortante WSS, heartbeat, et arrêt propre au {@code Ctrl-C}.
 *
 * <p>Codes de sortie : {@code 0} arrêt normal, {@code 2} usage/config invalide, {@code 3} appairage
 * refusé/erreur HTTP, {@code 4} jeton refusé sans code de réappairage disponible, {@code 5} gateway
 * injoignable au contrôle de vol, {@code 6} aucun transport n'a tenu (F-82 / SF-82-03),
 * {@code 1} erreur inattendue.</p>
 */
public final class RunnerMain {

    private final Console console;

    RunnerMain(Console console) {
        this.console = console;
    }

    public static void main(String[] args) {
        System.exit(new RunnerMain(new Console()).execute(args, System.getenv()));
    }

    int execute(String[] args, java.util.Map<String, String> env) {
        return execute(args, env, Path.of(System.getProperty("user.dir", ".")),
                Path.of(System.getProperty("user.home", ".")));
    }

    int execute(String[] args, java.util.Map<String, String> env, Path currentDir, Path home) {
        // Relevé réel (F-100 / SF-100-00) : un mode diagnostic à part, lancé à la main par le PO sur un
        // poste client. Il ne demande ni gateway ni racine, n'appaire pas, n'ouvre aucun transport —
        // il est donc aiguillé AVANT toute résolution de configuration.
        if (fr.claudegateway.runner.teams.TeamsSurveyCommand.requested(args)) {
            return fr.claudegateway.runner.teams.TeamsSurveyCommand.run(args, env, currentDir, System.in,
                    console::info, console::error);
        }
        // Reprise (F-46 / SF-46-01) : la mémoire est cherchée AVANT la résolution, puisque c'est
        // elle qui peut fournir la racine — on ne peut donc pas partir du workspace pour la trouver.
        SessionMemory.Located memory = SessionMemory.locate(currentDir, home).orElse(null);

        RunnerConfig config;
        try {
            config = RunnerConfig.resolve(args, env, memory);
        } catch (RunnerConfig.ConfigException e) {
            console.error(e.getMessage());
            console.info("Usage : java -jar claude-runner.jar --gateway <url> --root <racine du poste> "
                    + "--code <code-appairage> [--label <libellé>] [--heartbeat-interval <s>] "
                    + "[--no-bash] [--no-system-trust] "
                    + "[--transport auto|websocket|polling]");
            console.info("Vérifier l'accès sans appairer : java -jar claude-runner.jar "
                    + "--gateway <url> --check");
            console.info("La racine du poste est le dossier sous lequel vivent vos projets "
                    + "(par exemple ~/dev) : un seul appairage y suffit pour tous.");
            console.info("Reprise : java -jar claude-runner.jar — sans argument, depuis un poste "
                    + "déjà appairé.");
            return 2;
        }

        console.info("Runner claude-gateway (F-38).");
        // F-111 / SF-111-01 : la version réelle, dite dès la première ligne.
        console.info("Version   : " + RunnerBuild.current().id());
        if (config.resumedFrom() != null) {
            console.info(ResumeMessages.resumedFrom(config.resumedFrom()));
        }
        console.info("Gateway   : " + config.gatewayBaseUrl());
        console.info("Poste     : " + config.hostRoot() + " (racine — le projet d'un tour y donne "
                + "son dossier de départ)");
        // Le mode est dit dans les DEUX sens (F-38 / SF-38-19, D4) : le défaut d'avant venait de ce
        // qu'un runner restreint ne se signalait pas — on le découvrait au premier refus. Et il est
        // dit ICI, une seule fois (SF-38-26, D1) : il vient de la configuration, il est connu avant
        // toute connexion, et il ne changera plus de la vie du processus.
        commandModeLines(config.allowBash()).forEach(console::info);

        ProxyResolver proxyResolver = ProxyResolver.fromEnv(env);

        // Truststore (F-80 / SF-80-02) : le cacerts de la JDK PLUS le magasin du système, sans que
        // personne ait rien demandé (OQ-17, tranchée par le PO). Résolu ICI, avant tout, parce que
        // c'est de la configuration — aucune I/O réseau — et parce que la ligne de transparence
        // ci-dessous doit pouvoir l'annoncer. Magasin absent ou illisible : repli silencieux.
        TrustStores.Trust trust = TrustStores.resolve(config.systemTrust());

        // Observation TLS, UNE fois (F-80 / SF-80-02, D3). Elle précède la déclaration parce que
        // c'est elle qui peut nommer la racine d'entreprise, et qu'on ne nomme que ce que NOTRE
        // connexion a montré — jamais une racine moissonnée dans le magasin du poste (D2). Lecture
        // non validante de SF-80-01 : aucun octet applicatif n'y transite, et elle se tait sur
        // toute panne. Le résultat sert ensuite trois fois, sans seconde poignée de main.
        TlsProbe probe = TlsProbe.forRuntime(proxyResolver);
        Optional<TlsProbe.Seen> seen = probe.observe(config.gatewayBaseUrl());

        // Déclaration de transparence (F-57 / SF-57-01) : ce que fait ce programme, sous quels
        // droits (SF-38-18), par quelle route, à quoi il se fie (SF-80-02), et ce qu'il ne cherche
        // pas. Un bloc, pas des lignes dispersées : ces informations répondent toutes à la même
        // question — « qu'est-ce que ce programme fait sur ma machine ? » (D1).
        Privileges privileges = Privileges.detect();
        StartupDisclosure.lines(privileges, proxyResolver.route(), trust, config.systemTrust(),
                        seen.map(TlsProbe::enterpriseRootName).orElse(null))
                .forEach(console::info);
        // F-55 / SF-55-03 : un NO_PROXY à la forme Windows est accepté, et c'est dit — parce que le
        // MÊME NO_PROXY sera lu par `curl` dans le terminal d'à côté, où il ne marchera pas. Ce
        // n'est pas une erreur : rien n'est cassé ici, et la ligne n'apparaît que dans ce cas (D2).
        String noProxyNotice = proxyResolver.noProxyNotice();
        if (noProxyNotice != null) {
            console.info(noProxyNotice);
        }
        if (privileges.elevated()) {
            console.error("Ce runner tourne en root : Claude agira avec les droits de "
                    + "l'administrateur sur cette machine.");
            console.info("Lancez-le plutôt avec votre compte habituel, sauf si vous savez pourquoi "
                    + "vous faites autrement (conteneur, projet appartenant à root).");
        }

        // Plus de ligne « Proxy d'entreprise détecté » ici : la route est désormais dite dans le bloc
        // de transparence ci-dessus, avec son adresse expurgée et la variable qui l'a décidée.
        HttpClient httpClient = buildHttpClient(proxyResolver, trust);
        // F-190 / SF-190-06 : CE client sert aussi aux rapatriements (ffmpeg, whisper) et aux
        // remontées vers la gateway — proxy et racine d'entreprise compris.
        RunnerHttp.use(httpClient);

        // Contrôle de vol (SF-38-25) : la gateway est-elle joignable depuis CE terminal ? La question
        // se pose avant l'appairage, parce que sa réponse n'a rien de métier — et qu'un échec réseau
        // survenu au milieu de l'appairage mêlait deux sujets sans rapport (D4).
        NetworkPreflight.Verdict flight = new NetworkPreflight(httpClient, OperatingSystem.current())
                .verify(config.gatewayBaseUrl());
        if (flight.unreachable()) {
            console.error(flight.message());
            handshakeDiagnosis(flight, seen).ifPresent(console::error);
            return 5;
        }
        console.info("Réseau    : gateway joignable");

        // Interception TLS (F-57 / SF-57-02) sur le chemin nominal : une information de contexte, et
        // rien de plus. Elle réutilise l'observation du démarrage — la sonde ne décide de rien, se
        // tait au moindre doute, et n'a le droit de casser ni le démarrage, ni le code de sortie.
        seen.map(TlsProbe::contextLine).ifPresent(console::info);

        // Contrôle de vol SEUL (F-80 / SF-80-03) : on s'arrête ici. C'est le test de référence que
        // l'écran de mise en service propose — le seul qui emprunte exactement le chemin du runner,
        // là où un `curl` répond 200 sur un poste dont le proxy déchiffre le TLS. Il ne consomme
        // aucun code d'appairage, et n'écrit aucun jeton : il peut être rejoué autant qu'il faut.
        if (config.checkOnly()) {
            console.info("Contrôle de vol terminé (--check) : aucun appairage, aucune connexion "
                    + "ouverte, aucun jeton écrit.");
            return 0;
        }

        TokenStore tokenStore = new TokenStore(config.hostRoot(), home);

        String token;
        try {
            token = obtainToken(config, tokenStore, httpClient, home);
        } catch (RunnerConfig.ConfigException e) {
            console.error(e.getMessage());
            return 2;
        } catch (PairingClient.PairingException e) {
            console.error(e.getMessage());
            return 3;
        }

        // Repli de transport (SF-38-09) : le WebSocket d'abord, le long-polling HTTP si le reseau le
        // tue. Une session est portee par l'un OU l'autre, jamais les deux.
        TransportFallbackPolicy fallbackPolicy = new TransportFallbackPolicy(config.transport());
        // Journal de transport (F-82 / SF-82-03) : ce qui a ete tente, pourquoi ca a echoue, ce qui
        // a ete retenu. Il ne decide RIEN — la bascule reste celle de SF-38-09, inchangee.
        TransportJournal journal = new TransportJournal();
        if (config.transport() == RunnerConfig.Transport.WEBSOCKET) {
            journal.noFallback("--transport websocket impose la socket (retirez le drapeau pour "
                    + "autoriser le repli long-polling HTTP).");
        }
        RunnerConnection connection =
                new RunnerConnection(httpClient, config, console, fallbackPolicy, journal);
        // F-111 / SF-111-04 : la commande de mise à jour — téléchargement par CE client HTTP (proxy,
        // confiance d'entreprise), vérification par la clé embarquée, attente du calme, sortie 75.
        fr.claudegateway.runner.launcher.LauncherHome launcherHome =
                fr.claudegateway.runner.launcher.LauncherHome.resolve(env, home.toString());
        fr.claudegateway.runner.update.RunnerUpdater updater = new fr.claudegateway.runner.update.RunnerUpdater(
                new fr.claudegateway.runner.update.UpdateInstaller(httpClient, config.gatewayBaseUrl(),
                        fr.claudegateway.runner.update.UpdateVerifier.embedded(), launcherHome),
                launcherHome, fr.claudegateway.runner.launcher.LauncherWatch.underLauncher(env),
                RunnerBuild.current(), RunnerActivity::busy, System::exit, console);
        connection.withUpdater(updater);
        AtomicReference<PollingConnection> polling = new AtomicReference<>();
        AtomicBoolean shuttingDown = new AtomicBoolean(false);
        CountDownLatch stopped = new CountDownLatch(1);
        // Arrêt (F-82 / SF-82-01) : l'attente est BORNÉE, et l'échec de fermeture est dit. Le corps
        // du crochet vit dans RunnerShutdown — c'est le Runnable que la JVM exécute, et celui que le
        // test exécute : aucune imitation ne s'intercale entre les deux.
        // F-247 / SF-247-09 : avant de couper, la gateway peut relever l'état du poste (8 s au plus).
        Runnable departure = RunnerDeparture.request(httpClient, config.departureUrl(), token,
                RunnerShutdown.DEPARTURE);
        Runtime.getRuntime().addShutdownHook(new Thread(
                RunnerShutdown.task(shuttingDown, departure, RunnerShutdown.DEPARTURE, () -> {
                    connection.stop();
                    PollingConnection active = polling.get();
                    if (active != null) {
                        active.stop();
                    }
                }, stopped, RunnerShutdown.GRACE, console),
                "runner-shutdown"));
        // F-111 / SF-111-02 : sous un lanceur, le runner le surveille. Un lanceur tué sans crochet
        // (SIGKILL, fin de session brutale) ne doit pas laisser un runner orphelin connecté.
        fr.claudegateway.runner.launcher.LauncherWatch.startIfUnderLauncher(env, console);

        // F-249 / SF-249-02 : le dossier des mails Outlook, surveillé en arrière-plan (priorité minimale, jamais
        // pendant un travail). Le jeton est relu à chaque envoi : un réappairage le remplace.
        AtomicReference<String> currentToken = new AtomicReference<>(token);
        startMailDeposit(config, currentToken, console);
        startProcessWatch(config, currentToken, console);

        console.info("Appuyez sur Ctrl-C pour arrêter le runner.");
        try {
            runSession(token, config, console, httpClient, connection, fallbackPolicy, polling,
                    shuttingDown, journal);
            return transportVerdict(console, journal, shuttingDown);
        } catch (RunnerConnection.AuthRejectedException e) {
            console.warn(e.getMessage() + " — jeton effacé.");
            tokenStore.clear();
            if (config.pairingCode() != null) {
                console.info("Réappairage avec le code fourni…");
                try {
                    String fresh = new TokenAcquisition(console).obtain(Optional.empty(), true,
                            tokenStore.tokenFile(), () -> pairAndStore(config, tokenStore, httpClient, home))
                            .orElseThrow().token();
                    currentToken.set(fresh);
                    runSession(fresh, config, console, httpClient, connection, fallbackPolicy, polling,
                            shuttingDown, journal);
                    return transportVerdict(console, journal, shuttingDown);
                } catch (PairingClient.PairingException pe) {
                    console.error(pe.getMessage());
                    return 3;
                } catch (RunnerConnection.AuthRejectedException pe) {
                    console.error("Jeton fraîchement appairé également refusé : " + pe.getMessage());
                    return 4;
                }
            }
            console.error("Aucun code d'appairage fourni pour réappairer. Relancez avec --code.");
            return 4;
        } catch (RuntimeException e) {
            console.error("Erreur inattendue : " + e.getMessage());
            return 1;
        } finally {
            stopped.countDown();
        }
    }

    /**
     * F-293 / SF-293-02 — lance le suivi des process de fond (fichiers {@code CG_PROGRESS} et commandes de fond) et
     * la remontée de leur instantané ; ne casse jamais le démarrage.
     */
    static void startProcessWatch(RunnerConfig config, AtomicReference<String> token, Console console) {
        try {
            fr.claudegateway.runner.progress.ProcessWatcher.forRuntime(config.processesUrl(), token::get,
                    console::info).start();
            console.info("Process   : les travaux de fond qui publient leur progression sont suivis ("
                    + fr.claudegateway.runner.progress.ProgressPaths.root() + ").");
        } catch (RuntimeException e) {
            console.info("Process   : suivi des process de fond indisponible.");
        }
    }

    /** F-249 / SF-249-02 — prépare {@code <racine>/jarvis/mails/} et lance sa surveillance ; ne casse jamais le démarrage. */
    static void startMailDeposit(RunnerConfig config, AtomicReference<String> token, Console console) {
        try {
            fr.claudegateway.runner.mail.MailDepositWatcher watcher =
                    fr.claudegateway.runner.mail.MailDepositWatcher.forRuntime(config.hostRoot(),
                            config.mailDepositUrl(), token::get, console::info);
            if (watcher.prepare()) {
                console.info("Mails     : glissez vos mails Outlook dans " + watcher.dir()
                        + " (envoyés à Jarvis en arrière-plan).");
                watcher.start();
            } else {
                console.info("Mails     : dossier " + watcher.dir() + " impossible à créer — dépôt des mails inactif.");
            }
        } catch (RuntimeException e) {
            console.info("Mails     : surveillance du dossier indisponible.");
        }
    }

    /**
     * Ce que la console dit <b>au moment où la session se termine</b>, et le code de sortie qui en
     * découle (F-82 / SF-82-03).
     *
     * <p>Le défaut corrigé n'est pas le repli — l'instruction de SF-82-03 a établi qu'il est
     * présent, câblé et atteignable. C'est le <b>silence</b> : les messages de transport existaient,
     * dispersés dans le défilement, mais rien ne réunissait jamais quel transport avait été essayé,
     * pourquoi il avait échoué, et lequel avait été retenu. Et un échec <b>total</b> de transport
     * sortait en {@code 0}, « arrêt normal », ce qui dit « tout s'est bien passé » à qui lit le code
     * de sortie.</p>
     *
     * <p>Un arrêt <b>demandé</b> reste un {@code 0} même si rien ne s'était établi : l'utilisateur a
     * appuyé sur {@code Ctrl-C}, ce n'est pas une panne de réseau.</p>
     */
    static int transportVerdict(Console console, TransportJournal journal,
            AtomicBoolean shuttingDown) {
        journal.summaryLines().forEach(console::info);
        return journal.exitCode(shuttingDown.get());
    }

    /**
     * Ce que la console ajoute <b>sous</b> l'erreur d'un contrôle de vol échoué (F-80 / SF-80-01).
     *
     * <p>Le diagnostic passe désormais <b>avant</b> la sortie en {@code 5}. Le commentaire d'origine
     * — « sonder une gateway injoignable n'apprendrait rien » — est vrai d'un DNS muet et
     * <b>faux</b> d'un échec TLS : celui-ci prouve au contraire que la connexion a abouti et que le
     * serveur a présenté un certificat, lisible, qui explique tout.</p>
     *
     * <p>D'où la condition, stricte : <b>seul</b> un échec de poignée de main déclenche la sonde.
     * Sur un DNS muet ou un port fermé, sonder ferait attendre un délai complet pour ne rien
     * afficher.</p>
     */
    static Optional<String> handshakeDiagnosis(NetworkPreflight.Verdict verdict,
            Optional<TlsProbe.Seen> seen) {
        return verdict.tlsFailure() ? seen.map(TlsProbe::failureLines) : Optional.empty();
    }

    /**
     * Ce que la console dit de l'exécution de commandes, et l'<b>unique</b> endroit qui le dit
     * (F-38 / SF-38-26, D1).
     *
     * <p>Elle ne cite que le drapeau qui <b>agit</b>. Jusqu'ici la pile d'outils annonçait un second
     * message attribuant l'état à {@code --allow-bash}, qui n'a plus d'effet depuis SF-38-19 : dans
     * la branche restreinte, l'utilisateur recevait donc une consigne de réparation qui ne répare
     * pas — relancer avec {@code --allow-bash} en gardant {@code --no-bash} ne change rien, la
     * restriction l'emporte (SF-38-19, D3).</p>
     *
     * <p>{@code --allow-bash} reste accepté sans effet et <b>sans avertissement</b> : la
     * compatibilité des lignes de commande d'hier n'est pas touchée, seule leur description l'est.</p>
     */
    static java.util.List<String> commandModeLines(boolean allowBash) {
        if (allowBash) {
            return java.util.List.of(
                    "Commandes : autorisées — chacune demande votre autorisation à l'écran.");
        }
        return java.util.List.of(
                "Commandes : refusées (--no-bash) — seuls les outils fichiers sont disponibles.",
                "Relancez sans --no-bash pour autoriser l'exécution de commandes.");
    }

    /**
     * Deroule la session sur le transport retenu (F-38 / SF-38-09) : WebSocket, puis repli
     * long-polling si la boucle WS a renonce faute de tenir sur ce reseau. Un {@code Ctrl-C} pendant
     * la phase WebSocket n'enchaine PAS sur le repli : on s'arrete, c'est ce qui a ete demande.
     */
    private void runSession(String token, RunnerConfig config, Console console, HttpClient httpClient,
            RunnerConnection connection, TransportFallbackPolicy fallbackPolicy,
            AtomicReference<PollingConnection> polling, AtomicBoolean shuttingDown,
            TransportJournal journal) {
        if (!fallbackPolicy.startsWithPolling()) {
            connection.run(token);
            if (!connection.fellBackToPolling()) {
                return;
            }
        } else {
            console.info("Transport imposé : long-polling HTTP (--transport polling).");
        }
        if (shuttingDown.get()) {
            return;
        }
        PollingConnection fallback = new PollingConnection(
                new HttpPollingClient(httpClient, config, token), config, console, journal);
        fallback.withUpdater(connection.updater());
        polling.set(fallback);
        if (shuttingDown.get()) {
            // Arret demande pendant le montage : ne pas ouvrir une boucle que personne n'arretera.
            return;
        }
        fallback.run();
    }

    private String obtainToken(RunnerConfig config, TokenStore tokenStore, HttpClient httpClient,
            Path home) {
        // F-194 / SF-194-03 : un code fourni l'emporte sur le jeton stocké, sauf s'il est refusé.
        Optional<StoredToken> chosen = new TokenAcquisition(console).obtain(tokenStore.load(),
                config.pairingCode() != null, tokenStore.tokenFile(),
                () -> pairAndStore(config, tokenStore, httpClient, home));
        if (chosen.isEmpty()) {
            // Expiré et « jamais appairé ici » n'appellent pas le même geste : le message les
            // distingue (F-46 / SF-46-01). Et dans les deux cas il DIT ce qui manque — aucun code
            // n'est redemandé en silence, aucun appairage n'est tenté sans code (D3).
            throw new RunnerConfig.ConfigException(ResumeMessages.cannotResume(
                    tokenStore.tokenFile(), tokenStore.expiredAt().orElse(null)));
        }
        return chosen.get().token();
    }

    private StoredToken pairAndStore(RunnerConfig config, TokenStore tokenStore, HttpClient httpClient,
            Path home) {
        console.info("Appairage auprès de " + config.pairUrl() + "…");
        PairingClient client = new PairingClient(httpClient);
        StoredToken token = client.pair(config.pairUrl(), config.pairingCode(), config.label(),
                workspaceFolderName(config),
                System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT),
                Privileges.detect().elevated());
        tokenStore.save(token);
        console.info("Appairage réussi — jeton stocké dans " + tokenStore.tokenFile() + ".");
        rememberSession(config, home);
        return token;
    }

    /**
     * Mémorise de quoi <b>reprendre</b> (F-46 / SF-46-01) : la passerelle et la racine, écrites à
     * côté du jeton et sous le compte de l'utilisateur — jamais le jeton lui-même.
     *
     * <p>Best-effort assumé : un appairage qui vient de réussir ne doit pas échouer parce qu'un
     * dossier est en lecture seule. On le dit, et on continue (D4).</p>
     */
    private void rememberSession(RunnerConfig config, Path home) {
        SessionMemory memory = new SessionMemory(config.gatewayBaseUrl(),
                config.hostRoot().toString(), java.time.OffsetDateTime.now());
        java.util.List<Path> written = SessionMemory.remember(memory, config.hostRoot(), home);
        if (written.isEmpty()) {
            console.warn("Impossible de mémoriser la configuration de reprise : le prochain "
                    + "lancement redemandera --gateway et --workspace.");
            return;
        }
        console.info("Reprise mémorisée (" + written.get(0)
                + ") — relancez ensuite sans aucun argument.");
    }

    /**
     * Client du <b>trafic</b> — celui par lequel passent réellement l'appairage, les trames et les
     * résultats d'outils.
     *
     * <p>Il ne reçoit <b>jamais</b> le contexte permissif de la lecture de diagnostic
     * (F-80 / SF-80-01) : le truststore reste celui de la JVM, et un test le vérifie. C'est la
     * frontière qui rend la sonde acceptable — elle lit, elle ne transporte pas.</p>
     */
    static HttpClient buildHttpClient(ProxyResolver proxyResolver) {
        return buildHttpClient(proxyResolver, TrustStores.Trust.jdkOnly());
    }

    static HttpClient buildHttpClient(ProxyResolver proxyResolver, TrustStores.Trust trust) {
        HttpClient.Builder builder = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(java.time.Duration.ofSeconds(20));
        // Proxy : variables d'environnement d'entreprise si présentes, sinon sélecteur JVM par défaut
        // (propriétés système http(s).proxyHost).
        builder.proxy(proxyResolver.hasProxy() ? proxyResolver : ProxySelector.getDefault());
        // Truststore (F-80 / SF-80-02) : le cacerts de la JDK PLUS le magasin du système, quand ce
        // dernier apporte quelque chose. Sinon rien n'est posé et la JVM décide, comme avant. Le
        // WebSocket en dérive (newWebSocketBuilder), tout comme le long-polling et l'appairage :
        // un seul client, donc un seul truststore, pour TOUT le trafic du runner.
        if (trust != null && trust.context() != null) {
            builder.sslContext(trust.context());
        }
        return builder.build();
    }

    /**
     * Nom de la racine du POSTE — le <b>dernier segment</b>, jamais le chemin absolu (SF-38-15).
     * C'est ce que la gateway affichera ; elle n'a besoin de rien de plus.
     */
    private static String workspaceFolderName(RunnerConfig config) {
        java.nio.file.Path name = config.hostRoot().getFileName();
        return name == null ? null : name.toString();
    }
}
