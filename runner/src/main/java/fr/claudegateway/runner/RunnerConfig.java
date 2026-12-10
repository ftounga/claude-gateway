package fr.claudegateway.runner;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/**
 * Configuration du runner (F-38 / SF-38-03), résolue à partir des arguments CLI et de
 * l'environnement. Priorité : <b>argument CLI &gt; variable d'environnement</b>.
 *
 * <p>Arguments : {@code --gateway <url>}, {@code --root <racine du poste>}, {@code --code <code>},
 * {@code --label <libellé>}, {@code --heartbeat-interval <secondes>},
 * {@code --transport auto|websocket|polling}. Équivalents d'environnement :
 * {@code CLAUDE_RUNNER_GATEWAY}, {@code CLAUDE_RUNNER_ROOT}, {@code CLAUDE_RUNNER_CODE},
 * {@code CLAUDE_RUNNER_LABEL}, {@code CLAUDE_RUNNER_HEARTBEAT_INTERVAL},
 * {@code CLAUDE_RUNNER_TRANSPORT}.</p>
 *
 * <p><b>La racine est celle du poste</b> depuis F-48 / SF-48-02 : le dossier sous lequel vivent les
 * projets, et non plus un projet. {@code --workspace} (et {@code CLAUDE_RUNNER_WORKSPACE}) restent
 * acceptés et désignent la même chose — une ligne de commande valide hier ne doit pas échouer
 * demain. Le tour, lui, démarre plus bas : dans le sous-dossier que la gateway désigne à chaque
 * appel ({@link ProjectScopes}) — un point de départ, pas une borne (F-73 / SF-73-01).</p>
 *
 * <p>Cette classe ne fait aucune I/O réseau : elle valide le format et l'existence de la racine, et
 * dérive l'URI WSS. Elle est intégralement testable unitairement.</p>
 */
public final class RunnerConfig {

    private final String gatewayBaseUrl;
    private final Path workspaceRoot;
    private final String pairingCode;
    private final String label;
    private final Duration heartbeatInterval;
    private final boolean allowBash;
    private final boolean systemTrust;
    private final boolean checkOnly;
    private final Transport transport;
    private final Path resumedFrom;
    private final boolean allowTeams;
    private final int teamsPort;

    private RunnerConfig(String gatewayBaseUrl, Path workspaceRoot, String pairingCode,
            String label, Duration heartbeatInterval, boolean allowBash, boolean systemTrust,
            boolean checkOnly, Transport transport, Path resumedFrom, boolean allowTeams,
            String teamsPort) {
        this.allowTeams = allowTeams;
        this.teamsPort = fr.claudegateway.runner.teams.BrowserPort.resolve(teamsPort, name -> null);
        this.gatewayBaseUrl = gatewayBaseUrl;
        this.workspaceRoot = workspaceRoot;
        this.pairingCode = pairingCode;
        this.label = label;
        this.heartbeatInterval = heartbeatInterval;
        this.allowBash = allowBash;
        this.systemTrust = systemTrust;
        this.checkOnly = checkOnly;
        this.transport = transport;
        this.resumedFrom = resumedFrom;
    }

    /**
     * Analyse et valide la configuration sans mémoire de reprise : la forme d'origine, conservée
     * pour les appelants qui fournissent tout explicitement.
     */
    public static RunnerConfig resolve(String[] args, Map<String, String> env) {
        return resolve(args, env, null);
    }

    /**
     * Analyse et valide la configuration. En cas de paramètre invalide ou manquant, lève une
     * {@link ConfigException} portant le code de sortie {@code 2} (erreur d'usage).
     *
     * <p>Précédence (F-46 / SF-46-01) : <b>argument CLI &gt; variable d'environnement &gt; mémoire de
     * reprise</b>. La mémoire est le dernier recours — une commande explicite n'est jamais réécrite
     * par un fichier, et un poste où l'on a tapé quelque chose fait ce qui est tapé (D1).</p>
     */
    public static RunnerConfig resolve(String[] args, Map<String, String> env,
            SessionMemory.Located memory) {
        Map<String, String> cli = parseArgs(args);

        String gateway = pick(cli, "gateway", env, "CLAUDE_RUNNER_GATEWAY");
        // La racine est celle du POSTE depuis F-48 / SF-48-02 : une machine, un runner, et les
        // projets dessous. `--root` le dit ; `--workspace` reste accepté et désigne la même chose —
        // une ligne de commande valide hier ne doit pas échouer demain.
        String workspace = pick(cli, "root", env, "CLAUDE_RUNNER_ROOT");
        if (workspace == null) {
            workspace = pick(cli, "workspace", env, "CLAUDE_RUNNER_WORKSPACE");
        }
        String code = pick(cli, "code", env, "CLAUDE_RUNNER_CODE");
        String label = pick(cli, "label", env, "CLAUDE_RUNNER_LABEL");
        String heartbeat = pick(cli, "heartbeat-interval", env, "CLAUDE_RUNNER_HEARTBEAT_INTERVAL");
        // Exécution de commandes (F-38 / SF-38-19) : autorisée PAR DÉFAUT, et `--no-bash` la
        // restreint. Le drapeau d'origine était une seconde serrure devant une porte déjà
        // verrouillée — la porte de confirmation, elle, n'est pas désactivable. `--allow-bash`
        // reste accepté sans effet : une ligne de commande valide hier ne doit pas échouer demain.
        String noBash = pick(cli, "no-bash", env, "CLAUDE_RUNNER_NO_BASH");
        pick(cli, "allow-bash", env, "CLAUDE_RUNNER_ALLOW_BASH"); // toléré, sans effet (D2)
        // Confiance au magasin du système (F-80 / SF-80-02) : ACTIVE par défaut — OQ-17, tranchée
        // par le PO le 2026-09-12, « automatique et annoncé ». `--no-system-trust` est le drapeau
        // INVERSE : il rétablit la confiance stricte, c'est-à-dire le cacerts de la JDK seul.
        String noSystemTrust = pick(cli, "no-system-trust", env, "CLAUDE_RUNNER_NO_SYSTEM_TRUST");
        // Contrôle de vol seul (F-80 / SF-80-03) : joindre la gateway, dire ce qu'on voit, sortir.
        // Le test de référence d'un poste d'entreprise — le seul qui emprunte EXACTEMENT le chemin
        // du runner — coûtait jusqu'ici un code d'appairage, qui expire en 5 minutes.
        boolean checkOnly = isTrue(pick(cli, "check", env, "CLAUDE_RUNNER_CHECK"));
        // Volet Teams (F-87 / SF-87-03) : ACTIF par défaut, comme les autres capacités du runner —
        // il ne fait rien tant que personne ne le demande, et il ne peut rien faire sans un
        // navigateur lancé exprès par l'utilisateur. `--no-teams` le retire d'une machine où la
        // politique interne l'interdit ; la capacité n'est alors même pas annoncée à la gateway.
        String noTeams = pick(cli, "no-teams", env, "CLAUDE_RUNNER_NO_TEAMS");
        String teamsPort = pick(cli, "teams-port", env, fr.claudegateway.runner.teams.BrowserPort.ENV);
        String transport = pick(cli, "transport", env, "CLAUDE_RUNNER_TRANSPORT");

        // Reprise (F-46 / SF-46-01) : ce que la mémoire complète, et seulement ce qui manque. Une
        // mémoire relue n'est pas plus crue qu'une ligne de commande — elle repasse par les mêmes
        // validations plus bas, sinon un fichier édité à la main contournerait tout (D5).
        Path resumedFrom = null;
        if (memory != null) {
            if (gateway == null) {
                gateway = memory.memory().gateway();
                resumedFrom = memory.file();
            }
            if (workspace == null) {
                Path remembered = memory.resolveRoot()
                        .orElseThrow(() -> new ConfigException(ResumeMessages.rootGone(memory)));
                workspace = remembered.toString();
                resumedFrom = memory.file();
            }
        }

        if (gateway == null) {
            throw new ConfigException("--gateway est requis (URL de la gateway, ex: https://host/api)"
                    + ResumeMessages.noMemoryHint());
        }
        String normalizedGateway = normalizeGateway(gateway);

        if (workspace == null && checkOnly) {
            // F-80 / SF-80-03, D3 : un contrôle de vol ne touche aucun fichier. Exiger une racine
            // pour le lancer ajouterait un obstacle à l'outil censé en retirer un. Dès qu'une racine
            // EST fournie, elle repasse par les validations ordinaires ci-dessous.
            workspace = System.getProperty("user.dir", ".");
        }
        if (workspace == null) {
            throw new ConfigException("--root est requis (racine du poste : le dossier sous lequel "
                    + "vivent vos projets, par exemple ~/dev)"
                    + ResumeMessages.noMemoryHint());
        }
        Path root = Path.of(workspace).toAbsolutePath().normalize();
        if (!Files.exists(root)) {
            throw new ConfigException("--root n'existe pas : " + root
                    + swallowedSeparatorsHint(workspace));
        }
        if (!Files.isDirectory(root)) {
            throw new ConfigException("--root n'est pas un dossier : " + root);
        }

        String normalizedCode = (code == null || code.isBlank()) ? null : code.trim().toUpperCase();

        String normalizedLabel = label == null ? null : label.trim();
        if (normalizedLabel != null && normalizedLabel.length() > 100) {
            throw new ConfigException("--label dépasse 100 caractères");
        }

        Duration hb = Duration.ofSeconds(30);
        if (heartbeat != null && !heartbeat.isBlank()) {
            long seconds;
            try {
                seconds = Long.parseLong(heartbeat.trim());
            } catch (NumberFormatException e) {
                throw new ConfigException("--heartbeat-interval doit être un entier de secondes");
            }
            if (seconds <= 0) {
                throw new ConfigException("--heartbeat-interval doit être strictement positif");
            }
            hb = Duration.ofSeconds(seconds);
        }

        return new RunnerConfig(normalizedGateway, root, normalizedCode, normalizedLabel, hb,
                // Entre deux consignes contradictoires, on retient la plus restrictive (D3).
                !isTrue(noBash), !isTrue(noSystemTrust), checkOnly, Transport.parse(transport),
                resumedFrom, !isTrue(noTeams), teamsPort);
    }

    /** URL absolue de l'endpoint d'appairage, {@code {gateway}/runner/pair}. */
    public String pairUrl() {
        return gatewayBaseUrl + "/runner/pair";
    }

    /** Long-poll du repli de transport (F-38 / SF-38-09), {@code {gateway}/runner/poll}. */
    public String pollUrl() {
        return gatewayBaseUrl + "/runner/poll";
    }

    /** Dépôt des trames sortantes du repli, {@code {gateway}/runner/send}. */
    public String sendUrl() {
        return gatewayBaseUrl + "/runner/send";
    }

    /** F-247 / SF-247-09 — le relevé de départ, {@code {gateway}/runner/departure}. */
    public String departureUrl() {
        return gatewayBaseUrl + "/runner/departure";
    }

    /** F-249 / SF-249-02 — le dépôt d'un mail Outlook, {@code {gateway}/runner/mail-deposit}. */
    public String mailDepositUrl() {
        return gatewayBaseUrl + "/runner/mail-deposit";
    }

    /** L'instantané des process de fond (F-293 / SF-293-02), {@code {gateway}/runner/processes}. */
    public String processesUrl() {
        return gatewayBaseUrl + "/runner/processes";
    }

    /** Arrêt propre du repli, {@code {gateway}/runner/disconnect}. */
    public String disconnectUrl() {
        return gatewayBaseUrl + "/runner/disconnect";
    }

    /**
     * URI du canal WebSocket, dérivée de la gateway : schéma {@code https→wss} / {@code http→ws},
     * chemin {@code /runner/ws}, jeton porté en query param {@code token}.
     */
    public URI webSocketUri(String token) {
        URI base = URI.create(gatewayBaseUrl);
        String wsScheme = switch (base.getScheme()) {
            case "https" -> "wss";
            case "http" -> "ws";
            default -> throw new ConfigException("Schéma de gateway non supporté : " + base.getScheme());
        };
        String authority = base.getRawAuthority();
        String path = base.getRawPath() == null ? "" : base.getRawPath();
        // Le jeton runner est du Base64URL (SF-38-01) : sûr en query param sans ré-encodage.
        return URI.create(wsScheme + "://" + authority + path + "/runner/ws?token=" + token);
    }

    public String gatewayBaseUrl() {
        return gatewayBaseUrl;
    }

    /**
     * Racine du <b>poste</b> (F-48 / SF-48-02) : le dossier sous lequel vivent les projets. Un tour
     * démarre plus bas, dans le sous-dossier que la gateway désigne à chaque appel
     * ({@link ProjectScopes}) — sans que cela borne ce qu'il peut atteindre (F-73).
     */
    public Path hostRoot() {
        return workspaceRoot;
    }

    /**
     * Fichier de mémoire ayant fourni tout ou partie de la configuration (F-46 / SF-46-01), ou
     * {@code null} quand tout venait de la ligne de commande ou de l'environnement. Sert à le
     * <b>dire</b> au démarrage : une configuration venue d'un fichier doit être traçable à l'écran.
     */
    public Path resumedFrom() {
        return resumedFrom;
    }

    /** Code d'appairage, ou {@code null} si absent (auquel cas un jeton stocké est requis). */
    public String pairingCode() {
        return pairingCode;
    }

    public String label() {
        return label;
    }

    public Duration heartbeatInterval() {
        return heartbeatInterval;
    }

    /**
     * Exécution de commandes autorisée sur cette machine. <b>Vrai par défaut</b> depuis SF-38-19 :
     * le mode runner existe pour exécuter sur la machine, et la garde réelle n'est pas un drapeau au
     * lancement mais la porte de confirmation, qui n'est pas désactivable. La restriction se pose
     * avec {@code --no-bash} ou {@code CLAUDE_RUNNER_NO_BASH=true}.
     *
     * <p>{@code --allow-bash}, l'opt-in d'origine (SF-38-07), reste <b>accepté sans effet</b> pour
     * ne pas casser les lignes de commande antérieures ; aucun message utilisateur ne le cite plus
     * (SF-38-26).</p>
     */
    public boolean allowBash() {
        return allowBash;
    }

    /**
     * Confiance au magasin de certificats du système d'exploitation (F-80 / SF-80-02).
     *
     * <p><b>Vraie par défaut</b> — OQ-17, tranchée par le PO le 2026-09-12 : le runner additionne le
     * {@code cacerts} de la JDK et le magasin du poste <b>sans rien demander</b>, et l'annonce au
     * démarrage. C'est exactement la confiance que le navigateur et {@code curl} accordent déjà
     * là ; un runner qui refuse ce que le système accepte n'est pas plus sûr, il est seulement
     * inutilisable.</p>
     *
     * <p>{@code --no-system-trust} (ou {@code CLAUDE_RUNNER_NO_SYSTEM_TRUST=true}) rétablit la
     * confiance stricte.</p>
     */
    public boolean systemTrust() {
        return systemTrust;
    }

    /**
     * Volet Teams autorisé sur cette machine (F-87 / SF-87-03). <b>Vrai par défaut</b> : la liaison
     * ne fait rien tant qu'on ne la demande pas, et elle ne peut rien faire sans un navigateur que
     * l'utilisateur a lancé lui-même avec un port de débogage. {@code --no-teams} (ou
     * {@code CLAUDE_RUNNER_NO_TEAMS=true}) la retire — la capacité n'est alors pas même annoncée.
     */
    public boolean allowTeams() {
        return allowTeams;
    }

    /**
     * Port de débogage du navigateur à observer (F-87 / SF-87-03) : {@code --teams-port}, sinon
     * {@code CLAUDE_TEAMS_DEBUG_PORT}, sinon 9222. L'hôte, lui, n'est pas configurable : c'est
     * toujours la boucle locale.
     */
    public int teamsPort() {
        return teamsPort;
    }

    /**
     * Contrôle de vol <b>seul</b> (F-80 / SF-80-03) : joindre la gateway, dire ce qu'on voit, sortir.
     *
     * <p>Ni appairage, ni connexion, ni jeton. C'est le seul test qui emprunte <b>exactement</b> le
     * chemin du runner — celui que l'écran de mise en service propose désormais comme test de
     * référence, là où un {@code curl} conclut à tort sur un poste dont le proxy déchiffre le TLS.</p>
     *
     * <p>Il ne consomme <b>aucun code d'appairage</b> : sans ce drapeau, éprouver le chemin du
     * runner coûtait un code, qui expire en 5 minutes.</p>
     */
    public boolean checkOnly() {
        return checkOnly;
    }

    /**
     * Transport demandé (F-38 / SF-38-09). {@code AUTO} par défaut : WebSocket d'abord, repli
     * long-polling si le réseau le tue. {@code WEBSOCKET} ne se replie jamais, {@code POLLING} ne
     * tente même pas la socket (réseau déjà connu comme hostile).
     */
    public Transport transport() {
        return transport;
    }

    /** Un drapeau vaut « vrai » sur {@code true}, {@code 1}, {@code yes} ou {@code oui}. */
    private static boolean isTrue(String value) {
        if (value == null) {
            return false;
        }
        String v = value.trim().toLowerCase(java.util.Locale.ROOT);
        return v.equals("true") || v.equals("1") || v.equals("yes") || v.equals("oui");
    }

    /**
     * Explique le cas où le <b>shell</b> a mangé les antislashs d'un chemin Windows, ou chaîne vide
     * si ce n'est pas ce qui s'est produit (F-38 / SF-38-23).
     *
     * <p>Rencontré chez un client : {@code --workspace C:\Users\moi\projet} tapé sous Git Bash
     * arrive ici en {@code C:Usersmoiprojet}, parce que {@code \U} et {@code \m} y sont des
     * séquences d'échappement. Windows lit alors « lecteur C:, chemin <b>relatif</b> » et le résout
     * depuis le dossier courant — le message affichait donc un chemin doublé que l'utilisateur
     * n'avait jamais tapé, sans rien dire de son origine.</p>
     *
     * <p>On ne <b>corrige</b> rien : reconstruire les séparateurs serait deviner, et un runner qui
     * devine sa racine d'exécution est un runner qui écrira un jour au mauvais endroit (D2).</p>
     */
    static String swallowedSeparatorsHint(String workspace) {
        // Une lettre de lecteur immédiatement suivie d'autre chose qu'un séparateur : la signature
        // exacte du symptôme. « C:\Users » et « C:/Users » ne la déclenchent pas, ni un chemin Unix.
        if (workspace == null || !workspace.matches("^[A-Za-z]:[^\\\\/].*")) {
            return "";
        }
        return System.lineSeparator() + System.lineSeparator()
                + "Le chemin semble avoir perdu ses séparateurs : « " + workspace + " »."
                + System.lineSeparator()
                + "Sous Git Bash, les antislashs d'un chemin Windows sont interprétés comme des "
                + "échappements." + System.lineSeparator()
                + "Entourez le chemin de guillemets :  --workspace \"C:\\Users\\...\\projet\""
                + System.lineSeparator()
                + "ou utilisez des barres obliques :   --workspace C:/Users/.../projet";
    }

    private static String normalizeGateway(String raw) {
        String g = raw.trim();
        while (g.endsWith("/")) {
            g = g.substring(0, g.length() - 1);
        }
        URI uri;
        try {
            uri = URI.create(g);
        } catch (IllegalArgumentException e) {
            throw new ConfigException("--gateway n'est pas une URL valide : " + raw);
        }
        if (uri.getScheme() == null || uri.getHost() == null) {
            throw new ConfigException("--gateway doit être une URL absolue (http(s)://host[/path]) : " + raw);
        }
        if (!uri.getScheme().equals("http") && !uri.getScheme().equals("https")) {
            throw new ConfigException("--gateway doit utiliser http ou https : " + raw);
        }
        return g;
    }

    /**
     * Arguments qui n'attendent pas de valeur : {@code --allow-bash} seul vaut {@code true}, sans
     * avaler l'argument suivant. La forme {@code --allow-bash=false} reste acceptée.
     */
    private static final java.util.Set<String> BOOLEAN_FLAGS =
            java.util.Set.of("allow-bash", "no-bash", "no-system-trust", "check", "no-teams",
                    // F-111 / SF-111-02 : lu par le lanceur ; accepté sans effet par le runner.
                    "no-launcher");

    private static Map<String, String> parseArgs(String[] args) {
        Map<String, String> map = new HashMap<>();
        if (args == null) {
            return map;
        }
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if (arg == null || !arg.startsWith("--")) {
                throw new ConfigException("Argument inattendu : " + arg);
            }
            String key;
            String value;
            int eq = arg.indexOf('=');
            if (eq >= 0) {
                key = arg.substring(2, eq);
                value = arg.substring(eq + 1);
            } else {
                key = arg.substring(2);
                if (BOOLEAN_FLAGS.contains(key)) {
                    map.put(key, "true");
                    continue;
                }
                if (i + 1 >= args.length) {
                    throw new ConfigException("Valeur manquante pour --" + key);
                }
                value = args[++i];
            }
            map.put(key, value);
        }
        return map;
    }

    private static String pick(Map<String, String> cli, String cliKey, Map<String, String> env, String envKey) {
        String fromCli = cli.get(cliKey);
        if (fromCli != null && !fromCli.isBlank()) {
            return fromCli;
        }
        String fromEnv = env == null ? null : env.get(envKey);
        if (fromEnv != null && !fromEnv.isBlank()) {
            return fromEnv;
        }
        return null;
    }

    /**
     * Transport du canal runner (F-38 / SF-38-09). Le repli existe parce qu'un proxy d'entreprise
     * peut refuser l'{@code Upgrade} WebSocket — ou l'accepter puis couper la socket aussitôt.
     */
    public enum Transport {
        /** WebSocket d'abord, repli long-polling après des échecs répétés de transport. */
        AUTO,
        /** WebSocket uniquement : aucun repli, l'échec reste visible. */
        WEBSOCKET,
        /** Long-polling HTTP d'emblée, sans tenter la socket. */
        POLLING;

        /** Valeur par défaut ({@code AUTO}) si rien n'est fourni ; refuse toute valeur inconnue. */
        static Transport parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return AUTO;
            }
            return switch (raw.trim().toLowerCase(java.util.Locale.ROOT)) {
                case "auto" -> AUTO;
                case "websocket", "ws" -> WEBSOCKET;
                case "polling", "http", "long-polling" -> POLLING;
                default -> throw new ConfigException(
                        "--transport doit valoir auto, websocket ou polling : " + raw);
            };
        }
    }

    /** Erreur de configuration : usage invalide, code de sortie {@code 2}. */
    public static final class ConfigException extends RuntimeException {
        public ConfigException(String message) {
            super(message);
        }
    }
}
