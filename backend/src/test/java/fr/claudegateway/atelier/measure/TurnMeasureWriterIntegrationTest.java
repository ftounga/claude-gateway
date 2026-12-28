package fr.claudegateway.atelier.measure;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/**
 * La mesure par tour en base (F-188 / SF-188-03) : écriture, purge d'un compte, purge par âge. Et la
 * divergence du ruban (F-229 / SF-229-01) : deux tours réels de la boucle, sur fournisseur bouchon, avec
 * la vraie base — nominal, troncature, compaction, deux chantiers, isolation entre utilisateurs.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TurnMeasureWriterIntegrationTest {

    @Autowired private TurnMeasureWriter writer;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private fr.claudegateway.atelier.FrozenSystemStore frozenSystems;

    private static TurnMeasure measure(UUID userId, Instant at) {
        return new TurnMeasure(userId, UUID.randomUUID(), null, "claude-opus-5-5", at, 42_000L, 3,
                "réponse finale", 150_000L, 400_000L, 12_000L, 3_000L, 450_000L, 2_000L, 380_000L,
                15_000L, 1, 2, 1, null, null);
    }

    @Test
    void aTurnIsWrittenWithItsNumbersOnly() {
        UUID userId = UUID.randomUUID();
        writer.write(measure(userId, Instant.now()));

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT * FROM atelier_turn_measures WHERE user_id = ?", userId);
        assertThat(row.get("iterations")).isEqualTo(3);
        assertThat(row.get("stop_cause")).isEqualTo("réponse finale");
        assertThat(((Number) row.get("max_context_tokens")).longValue()).isEqualTo(150_000L);
        assertThat(((Number) row.get("first_pass_cache_write")).longValue()).isEqualTo(12_000L);
        assertThat(((Number) row.get("later_cache_write")).longValue()).isEqualTo(3_000L);
        assertThat(row.get("runner_refusals")).isEqualTo(2);
        assertThat(row.get("runner_busy_waits")).isEqualTo(1);
    }

    @Test
    void deletingAnAccountPurgesOnlyItsMeasures() {
        UUID leaving = UUID.randomUUID();
        UUID staying = UUID.randomUUID();
        writer.write(measure(leaving, Instant.now()));
        writer.write(measure(staying, Instant.now()));

        writer.deleteByUserId(leaving);

        assertThat(count(leaving)).isZero();
        assertThat(count(staying)).isEqualTo(1);
    }

    @Test
    void measuresOlderThanTheRetentionArePurged() {
        UUID userId = UUID.randomUUID();
        writer.write(measure(userId, Instant.now().minus(Duration.ofDays(200))));
        writer.write(measure(userId, Instant.now().minus(Duration.ofDays(10))));

        writer.purgeOlderThan(Instant.now().minus(Duration.ofDays(TurnMeasureWriter.RETENTION_DAYS)));

        assertThat(count(userId)).isEqualTo(1);
    }

    @Test
    void aWriteFailureNeverReachesTheCaller() {
        TurnMeasureWriter broken = new TurnMeasureWriter(new JdbcTemplate()); // sans source : échoue
        broken.write(measure(UUID.randomUUID(), Instant.now()));
    }

    // ------------------------------------------------------------------ F-296 / SF-296-03

    @Test
    void theReadDelegationsOfTheTurnAreCounted() {
        UUID userId = UUID.randomUUID();
        TurnMeasure base = measure(userId, Instant.now());
        writer.write(new TurnMeasure(base.userId(), base.workspaceId(), base.hostId(), base.model(),
                base.occurredAt(), base.durationMs(), base.iterations(), base.stopCause(), base.maxContextTokens(),
                base.totalContextTokens(), base.firstPassCacheWrite(), base.laterCacheWrite(), base.inputTokens(),
                base.outputTokens(), base.cacheReadTokens(), base.cacheWriteTokens(), base.webSearchRequests(),
                base.runnerRefusals(), base.runnerBusyWaits(), null, null, null,
                new TurnMeasure.Delegations(9, 8, 8)));
        UUID without = UUID.randomUUID();
        writer.write(measure(without, Instant.now()));

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT * FROM atelier_turn_measures WHERE user_id = ?", userId);
        assertThat(row.get("read_delegations")).isEqualTo(9);
        assertThat(row.get("read_delegation_failures")).isEqualTo(8);
        assertThat(row.get("read_delegation_denials")).isEqualTo(8);
        Map<String, Object> none = jdbcTemplate.queryForMap(
                "SELECT * FROM atelier_turn_measures WHERE user_id = ?", without);
        assertThat(none.get("read_delegation_failures")).isNull();
    }

    // ------------------------------------------------------------------ F-229 / SF-229-01

    @Test
    void theRibbonColumnsHoldOnlyHashesAndNumbers() {
        UUID userId = UUID.randomUUID();
        String fingerprint = "[[\"0123456789abcdef\",12],[\"fedcba9876543210\",3]]";
        writer.write(withRibbon(measure(userId, Instant.now()), new TurnMeasure.Ribbon(fingerprint,
                new RibbonDivergence(1, 3L, RibbonDivergence.Cause.RESULT_TRUNCATED), 42L)));

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT * FROM atelier_turn_measures WHERE user_id = ?", userId);
        assertThat(row.get("ribbon_fingerprint")).hasToString(fingerprint);
        assertThat(row.get("prefix_divergence_index")).isEqualTo(1);
        assertThat(((Number) row.get("prefix_lost_chars")).longValue()).isEqualTo(3L);
        assertThat(row.get("prefix_divergence_cause")).isEqualTo("RESULT_TRUNCATED");
        assertThat(((Number) row.get("replay_cut_chars")).longValue()).isEqualTo(42L);
    }

    @Test
    void aFingerprintOutOfContractIsNotStored() {
        UUID userId = UUID.randomUUID();
        writer.write(withRibbon(measure(userId, Instant.now()),
                new TurnMeasure.Ribbon("[[\"du texte de conversation\",3]]", null, -5L)));

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT * FROM atelier_turn_measures WHERE user_id = ?", userId);
        assertThat(row.get("ribbon_fingerprint")).isNull();
        assertThat(((Number) row.get("replay_cut_chars")).longValue()).isZero();
    }

    @Test
    void twoTurnsWithoutLongOutputProlongTheRibbon() {
        Thread thread = new Thread();
        thread.provider.enqueueToolCall("bash", "command", "ls");
        thread.provider.enqueueFinal("Premier tour fini.");
        thread.bashReturns("court");
        thread.chat(null, "premier");
        thread.provider.enqueueFinal("Second tour fini.");
        thread.chat(null, "second");

        List<Map<String, Object>> rows = thread.rows();
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).get("prefix_divergence_cause")).isEqualTo("NO_PREVIOUS");
        assertThat(rows.get(0).get("prefix_divergence_index")).isNull();
        assertThat(((Number) rows.get(0).get("replay_cut_chars")).longValue()).isZero();
        assertThat(rows.get(1).get("prefix_divergence_index")).isEqualTo(-1);
        assertThat(((Number) rows.get(1).get("prefix_lost_chars")).longValue()).isZero();
        assertThat(rows.get(1).get("ribbon_fingerprint")).isNotNull();
    }

    @Test
    void aLongBashResultTruncatedAtStorageIsTheCause() {
        Thread thread = new Thread();
        thread.provider.enqueueToolCall("bash", "command", "cat gros.log");
        thread.provider.enqueueFinal("Lu.");
        thread.bashReturns("x".repeat(20_000));
        thread.chat(null, "lis le journal");
        long surplus = thread.sentToolResultLength(0) - 8_000L;
        assertThat(surplus).isPositive();
        thread.provider.enqueueFinal("Suite.");
        thread.chat(null, "et ensuite ?");

        List<Map<String, Object>> rows = thread.rows();
        assertThat(((Number) rows.get(0).get("replay_cut_chars")).longValue()).isEqualTo(surplus);
        assertThat(rows.get(1).get("prefix_divergence_cause")).isEqualTo("RESULT_TRUNCATED");
        assertThat(((Number) rows.get(1).get("prefix_lost_chars")).longValue()).isGreaterThanOrEqualTo(surplus);
        assertThat(((Number) rows.get(1).get("replay_cut_chars")).longValue()).isZero();
    }

    @Test
    void aCompactionBetweenTwoTurnsIsTheCause() {
        Thread thread = new Thread();
        thread.provider.enqueueFinal("Premier.");
        thread.chat(null, "premier");
        thread.workspace.setChatThreadSummary("## Objectif\nreprendre");
        thread.provider.enqueueFinal("Second.");
        thread.chat(null, "second");

        List<Map<String, Object>> rows = thread.rows();
        assertThat(rows.get(1).get("prefix_divergence_cause")).isEqualTo("COMPACTION");
        assertThat(rows.get(1).get("prefix_divergence_index")).isEqualTo(0);
    }

    @Test
    void twoChantiersOfOneTerminalEachCompareToTheirOwnPreviousTurn() {
        Thread thread = new Thread();
        thread.provider.enqueueFinal("Chantier 1, premier.");
        thread.chat(1, "un");
        thread.provider.enqueueFinal("Chantier 2, premier.");
        thread.chat(2, "deux");
        thread.provider.enqueueFinal("Chantier 1, second.");
        thread.chat(1, "un encore");
        thread.provider.enqueueFinal("Chantier 2, second.");
        thread.chat(2, "deux encore");

        List<Map<String, Object>> rows = thread.rows();
        assertThat(rows).extracting(r -> r.get("chantier_number")).containsExactly(1, 2, 1, 2);
        assertThat(rows.get(0).get("prefix_divergence_cause")).isEqualTo("NO_PREVIOUS");
        // Le premier tour du chantier 2 ne se compare pas au chantier 1 : il n'a pas de précédent.
        assertThat(rows.get(1).get("prefix_divergence_cause")).isEqualTo("NO_PREVIOUS");
        // Chaque second tour est comparé au ruban de SON chantier : ce qu'il perd se compte sur ce ruban-là.
        // (La consigne d'un tour de chantier porte la note de son fil, que l'historique rejoué ne porte
        // pas : le ruban diverge dès la consigne précédente — c'est ce que la mesure doit révéler.)
        assertThat(rows.get(2).get("prefix_divergence_index")).isEqualTo(0);
        assertThat(((Number) rows.get(2).get("prefix_lost_chars")).longValue())
                .isEqualTo(totalChars(rows.get(0))).isNotEqualTo(totalChars(rows.get(1)));
        assertThat(((Number) rows.get(3).get("prefix_lost_chars")).longValue())
                .isEqualTo(totalChars(rows.get(1)));
        assertThat(writer.previousFingerprint(thread.userId, thread.workspaceId, 1))
                .isEqualTo(rows.get(2).get("ribbon_fingerprint"));
        assertThat(writer.previousFingerprint(thread.userId, thread.workspaceId, null)).isNull();
    }

    @Test
    void theSystemAndToolsSentAreFingerprintedAndAChangeIsTheCause() {
        Thread thread = new Thread();
        thread.provider.enqueueFinal("Premier.");
        thread.chat(null, "premier");
        thread.provider.enqueueFinal("Second.");
        thread.chat(null, "second");

        List<Map<String, Object>> rows = thread.rows();
        // F-305 / SF-305-01 : mêmes consigne et outils d'un tour à l'autre, empreintes égales, aucune cause.
        assertThat((String) rows.get(0).get("system_hash")).hasSize(16);
        assertThat((String) rows.get(0).get("tools_hash")).hasSize(16);
        assertThat(rows.get(1).get("system_hash")).isEqualTo(rows.get(0).get("system_hash"));
        assertThat(rows.get(1).get("tools_hash")).isEqualTo(rows.get(0).get("tools_hash"));
        assertThat(rows.get(1).get("prefix_divergence_cause")).isNull();

        // La consigne du dernier tour diffère (date, CLAUDE.md, déploiement…) : le tour suivant le dit, même si ses
        // messages prolongent le ruban à l'identique.
        jdbcTemplate.update("UPDATE atelier_turn_measures SET system_hash = '0000000000000000' WHERE user_id = ? "
                + "AND occurred_at = (SELECT max(occurred_at) FROM atelier_turn_measures WHERE user_id = ?)",
                thread.userId, thread.userId);
        thread.provider.enqueueFinal("Troisième.");
        thread.chat(null, "troisième");
        rows = thread.rows();
        assertThat(rows.get(2).get("prefix_divergence_cause")).isEqualTo("SYSTEM_CHANGED");
        assertThat(rows.get(2).get("prefix_divergence_index")).isEqualTo(-1);

        // Outils seuls différents.
        jdbcTemplate.update("UPDATE atelier_turn_measures SET tools_hash = '1111111111111111' WHERE user_id = ? "
                + "AND occurred_at = (SELECT max(occurred_at) FROM atelier_turn_measures WHERE user_id = ?)",
                thread.userId, thread.userId);
        thread.provider.enqueueFinal("Quatrième.");
        thread.chat(null, "quatrième");
        assertThat(thread.rows().get(3).get("prefix_divergence_cause")).isEqualTo("TOOLS_CHANGED");
    }

    @Test
    void previousPrefixHashesStayInTheirOwnThreadAndAccount() {
        UUID userId = UUID.randomUUID();
        UUID workspaceId = UUID.randomUUID();
        writer.write(new TurnMeasure(userId, workspaceId, null, "m", Instant.now().minusSeconds(10), 1L, 1, "fin",
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2,
                new TurnMeasure.Ribbon(null, null, 0L, null, null, "aaaaaaaaaaaaaaaa", "bbbbbbbbbbbbbbbb")));
        writer.write(new TurnMeasure(userId, workspaceId, null, "m", Instant.now(), 1L, 1, "fin",
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, null,
                new TurnMeasure.Ribbon(null, null, 0L, null, null, "cccccccccccccccc", null)));

        assertThat(writer.previousPrefixHashes(userId, workspaceId, 2))
                .containsExactly("aaaaaaaaaaaaaaaa", "bbbbbbbbbbbbbbbb");
        assertThat(writer.previousPrefixHashes(userId, workspaceId, null)).containsExactly("cccccccccccccccc", null);
        assertThat(writer.previousPrefixHashes(UUID.randomUUID(), workspaceId, 2)).isNull();
        assertThat(writer.previousPrefixHashes(userId, workspaceId, 3)).isNull();
    }

    private static java.time.Clock dayAt(String instant) {
        return java.time.Clock.fixed(Instant.parse(instant), java.time.ZoneOffset.UTC);
    }

    private static String lastUserText(List<fr.claudegateway.agent.AgentMessage> request) {
        fr.claudegateway.agent.AgentMessage last = request.get(request.size() - 1);
        return ((fr.claudegateway.agent.AgentContentBlock.Text) last.content().get(0)).text();
    }

    @Test
    void withoutFreezeANewDayChangesTheSystemSent() {
        // F-305 : la cause, prouvée sur la boucle réelle — la date du jour est dans la consigne système.
        Thread thread = new Thread();
        thread.service.setSentRibbonStore(new MemoryRibbons());
        thread.service.setClock(dayAt("2026-12-17T21:00:00Z"));
        thread.provider.enqueueFinal("Le soir.");
        thread.chat(null, "soir");
        thread.service.setClock(dayAt("2026-12-18T09:00:00Z"));
        thread.provider.enqueueFinal("Le matin.");
        thread.chat(null, "matin");

        assertThat(thread.provider.systemSnapshots.get(0)).contains("2026-12-17");
        assertThat(thread.provider.systemSnapshots.get(1)).contains("2026-12-18");
        assertThat(thread.rows().get(1).get("prefix_divergence_cause")).isEqualTo("SYSTEM_CHANGED");
    }

    @Test
    void aNewDayKeepsTheSystemAndAnnouncesTheDateInTheMessage() {
        Thread thread = new Thread();
        thread.service.setSentRibbonStore(new MemoryRibbons());
        thread.service.setFrozenSystemStore(frozenSystems);
        thread.service.setClock(dayAt("2026-12-17T21:00:00Z"));
        thread.provider.enqueueFinal("Le soir.");
        thread.chat(null, "soir");
        thread.service.setClock(dayAt("2026-12-18T09:00:00Z"));
        thread.provider.enqueueFinal("Le matin.");
        thread.chat(null, "matin");
        thread.provider.enqueueFinal("Encore.");
        thread.chat(null, "encore");

        // La même consigne, à l'octet près, aux trois tours : le raisonnement passé reste valide.
        assertThat(thread.provider.systemSnapshots).hasSize(3);
        assertThat(thread.provider.systemSnapshots.get(1)).isEqualTo(thread.provider.systemSnapshots.get(0))
                .contains("Date du jour : 2026-12-17");
        assertThat(thread.provider.systemSnapshots.get(2)).isEqualTo(thread.provider.systemSnapshots.get(0));
        // Le changement est dit une fois, dans le message du matin…
        List<fr.claudegateway.agent.AgentMessage> morning = thread.provider.requestSnapshots.get(1);
        assertThat(lastUserText(morning)).startsWith(
                "[Mise à jour de la consigne système")
                .contains("- Date du jour : 2026-12-17\n+ Date du jour : 2026-12-18\n").endsWith("matin");
        // … puis rejoué tel quel (ruban) et non répété.
        List<fr.claudegateway.agent.AgentMessage> later = thread.provider.requestSnapshots.get(2);
        assertThat(lastUserText(later)).doesNotContain("Mise à jour de la consigne").endsWith("encore");
        assertThat(later.subList(0, morning.size())).isEqualTo(morning);

        List<Map<String, Object>> rows = thread.rows();
        assertThat(rows.get(1).get("system_hash")).isEqualTo(rows.get(0).get("system_hash"));
        assertThat(rows.get(2).get("system_hash")).isEqualTo(rows.get(0).get("system_hash"));
        assertThat(rows).extracting(r -> r.get("prefix_divergence_cause")).doesNotContain("SYSTEM_CHANGED");
    }

    private static long totalChars(Map<String, Object> row) {
        return RibbonFingerprint.parse(String.valueOf(row.get("ribbon_fingerprint"))).charsFrom(0);
    }

    @Test
    void bobIsNeverComparedToAlice() {
        UUID sharedWorkspace = UUID.randomUUID();
        Thread alice = new Thread(UUID.randomUUID(), sharedWorkspace);
        alice.provider.enqueueFinal("Pour Alice.");
        alice.chat(null, "alice");
        Thread bob = new Thread(UUID.randomUUID(), sharedWorkspace);
        bob.provider.enqueueFinal("Pour Bob.");
        bob.chat(null, "bob");

        assertThat(writer.previousFingerprint(bob.userId, sharedWorkspace, null))
                .isEqualTo(bob.rows().get(0).get("ribbon_fingerprint"))
                .isNotEqualTo(alice.rows().get(0).get("ribbon_fingerprint"));
        assertThat(bob.rows().get(0).get("prefix_divergence_cause")).isEqualTo("NO_PREVIOUS");
    }

    @Test
    void eachCallChainsToThePreviousResponseOfItsOwnThread() {
        Thread thread = new Thread();
        thread.provider.enqueueToolCall("bash", "command", "ls");
        thread.provider.enqueueFinal("Chantier 1, premier.");
        thread.bashReturns("court");
        thread.chat(1, "un");
        thread.provider.enqueueFinal("Chantier 2, premier.");
        thread.chat(2, "deux");
        thread.provider.enqueueTurn(new fr.claudegateway.agent.AgentTurn("Chantier 1, second.", List.of(), true,
                5, 5).withDiagnostics(new fr.claudegateway.agent.AgentCallDiagnostics("resp_x", "messages_changed",
                        23_000L, 4)));
        thread.chat(1, "un encore");

        // Dans le tour : la 2e passe se chaîne à la 1re. D'un tour à l'autre : au dernier appel du MÊME fil.
        assertThat(thread.provider.previousResponseIds).containsExactly(null, "resp_1", null, "resp_2");
        List<Map<String, Object>> rows = thread.rows();
        assertThat(rows.get(0).get("last_response_id")).isEqualTo("resp_2");
        assertThat(rows.get(1).get("last_response_id")).isEqualTo("resp_3");
        assertThat(rows.get(2).get("last_response_id")).isEqualTo("resp_x");
        assertThat(rows.get(2).get("first_cache_miss_reason")).isEqualTo("messages_changed");
        assertThat(((Number) rows.get(2).get("first_cache_missed_tokens")).longValue()).isEqualTo(23_000L);
        assertThat(rows.get(2).get("thinking_replayed")).isEqualTo(4);
        assertThat(rows.get(2).get("thinking_dropped")).isEqualTo(0);
        assertThat(rows.get(2).get("thinking_dropped_total")).isEqualTo(0);
        assertThat(writer.previousResponseId(thread.userId, thread.workspaceId, 1)).isEqualTo("resp_x");
        assertThat(writer.previousResponseId(thread.userId, thread.workspaceId, null)).isNull();
        assertThat(writer.previousResponseId(UUID.randomUUID(), thread.workspaceId, 1)).isNull();
    }

    /** Magasin de rubans en mémoire (F-276 / SF-276-02) : l'historique du banc l'est aussi. */
    private static class MemoryRibbons implements fr.claudegateway.atelier.SentRibbonStore {
        final Map<UUID, String> byMessage = new java.util.concurrent.ConcurrentHashMap<>();

        @Override
        public boolean replayEnabled() {
            return true;
        }

        @Override
        public void save(UUID userId, UUID messageId, String json) {
            byMessage.put(messageId, json);
        }

        @Override
        public Map<UUID, String> load(UUID userId, java.util.Collection<UUID> ids) {
            Map<UUID, String> found = new java.util.HashMap<>();
            ids.forEach(id -> {
                if (byMessage.containsKey(id)) {
                    found.put(id, byMessage.get(id));
                }
            });
            return found;
        }

        @Override
        public int purgeBefore(UUID userId, UUID workspaceId, java.time.OffsetDateTime frontier) {
            return 0;
        }
    }

    @Test
    void withTheSentRibbonTheNextTurnProlongsExactlyWhatWasSent() {
        Thread thread = new Thread();
        MemoryRibbons ribbons = new MemoryRibbons();
        thread.service.setSentRibbonStore(ribbons);
        thread.provider.enqueueToolCallWithReasoning("bash", "sig-etape", "command", "cat gros.log");
        thread.provider.enqueueTurn(new fr.claudegateway.agent.AgentTurn("Lu.", List.of(), true, 5, 5, false,
                List.of(new fr.claudegateway.agent.AgentContentBlock.Reasoning("conclusion", "sig-fin"))));
        thread.bashReturns("z".repeat(20_000));
        // Un tour de chantier : sa consigne porte la note de son fil — augmentée, jamais rejouée avant F-276.
        thread.chat(1, "lis le journal");
        thread.provider.enqueueFinal("Suite.");
        thread.chat(1, "et ensuite ?");

        List<List<fr.claudegateway.agent.AgentMessage>> sent = thread.provider.requestSnapshots;
        assertThat(sent).hasSize(3);
        List<fr.claudegateway.agent.AgentMessage> lastOfTurn1 = sent.get(1);
        List<fr.claudegateway.agent.AgentMessage> firstOfTurn2 = sent.get(2);
        // Append-only : le 1er appel du tour 2 commence par EXACTEMENT le dernier envoi du tour 1…
        assertThat(firstOfTurn2.subList(0, lastOfTurn1.size())).isEqualTo(lastOfTurn1);
        // … suivi de sa dernière réponse réelle, raisonnement signé compris.
        assertThat(firstOfTurn2.get(lastOfTurn1.size())).isEqualTo(fr.claudegateway.agent.AgentMessage.assistant(
                List.of(new fr.claudegateway.agent.AgentContentBlock.Reasoning("conclusion", "sig-fin"),
                        new fr.claudegateway.agent.AgentContentBlock.Text("Lu."))));
        // Le résultat long est rejoué entier (il était coupé à 8 000 caractères).
        assertThat(thread.sentToolResultLength(1)).isEqualTo(thread.sentToolResultLength(0));

        List<Map<String, Object>> rows = thread.rows();
        assertThat(rows.get(1).get("prefix_divergence_index")).isEqualTo(-1);
        assertThat(rows.get(1).get("ribbon_replayed_turns")).isEqualTo(1);
        assertThat(((Number) rows.get(0).get("ribbon_chars")).longValue()).isGreaterThan(20_000L);
        assertThat(ribbons.byMessage).hasSize(2);
    }

    @Test
    void withoutTheSentRibbonTheReplayIsTheOneOfBefore() {
        Thread with = new Thread();
        MemoryRibbons ribbons = new MemoryRibbons();
        with.service.setSentRibbonStore(new MemoryRibbons() {
            @Override
            public boolean replayEnabled() {
                return false; // Coupe-circuit : le rangement continue, le rejeu est celui d'avant.
            }

            @Override
            public void save(UUID userId, UUID messageId, String json) {
                ribbons.save(userId, messageId, json);
            }
        });
        Thread plain = new Thread();
        for (Thread thread : List.of(with, plain)) {
            thread.provider.enqueueToolCall("bash", "command", "cat gros.log");
            thread.provider.enqueueFinal("Lu.");
            thread.bashReturns("y".repeat(12_000));
            thread.chat(null, "lis");
            thread.provider.enqueueFinal("Suite.");
            thread.chat(null, "ensuite");
        }

        assertThat(rendered(with.provider.requestSnapshots)).isEqualTo(rendered(plain.provider.requestSnapshots));
        assertThat(ribbons.byMessage).hasSize(2);
    }

    @Test
    void theRequestSentIsIdenticalWithAndWithoutTheMeasure() {
        Thread measured = new Thread();
        Thread plain = new Thread();
        plain.service.setTurnMeasureWriter(null);
        for (Thread thread : List.of(measured, plain)) {
            thread.provider.enqueueToolCall("bash", "command", "cat gros.log");
            thread.provider.enqueueFinal("Lu.");
            thread.bashReturns("y".repeat(12_000));
            thread.chat(null, "lis");
            thread.provider.enqueueFinal("Suite.");
            thread.chat(null, "ensuite");
        }

        assertThat(measured.provider.requestSnapshots).hasSize(3);
        assertThat(rendered(measured.provider.requestSnapshots))
                .isEqualTo(rendered(plain.provider.requestSnapshots));
    }

    /** Le corps tel que le fournisseur le reçoit, sérialisé : rôles, blocs et champs, dans l'ordre. */
    private static List<String> rendered(List<List<fr.claudegateway.agent.AgentMessage>> requests) {
        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        return requests.stream().map(messages -> {
            try {
                return mapper.writeValueAsString(messages);
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                throw new IllegalStateException(e);
            }
        }).toList();
    }

    private static TurnMeasure withRibbon(TurnMeasure m, TurnMeasure.Ribbon ribbon) {
        return new TurnMeasure(m.userId(), m.workspaceId(), m.hostId(), m.model(), m.occurredAt(),
                m.durationMs(), m.iterations(), m.stopCause(), m.maxContextTokens(), m.totalContextTokens(),
                m.firstPassCacheWrite(), m.laterCacheWrite(), m.inputTokens(), m.outputTokens(),
                m.cacheReadTokens(), m.cacheWriteTokens(), m.webSearchRequests(), m.runnerRefusals(),
                m.runnerBusyWaits(), m.chantierNumber(), ribbon);
    }

    /**
     * Un fil d'atelier réel — la vraie boucle, le vrai rejeu, la vraie base de mesure — dont seuls le
     * fournisseur (bouchon), le poste et l'historique (en mémoire) sont simulés.
     */
    private final class Thread {

        final UUID userId;
        final UUID workspaceId;
        final UUID hostId = UUID.randomUUID();
        final fr.claudegateway.agent.StubAiAgentProvider provider = new fr.claudegateway.agent.StubAiAgentProvider();
        final fr.claudegateway.atelier.Workspace workspace = new fr.claudegateway.atelier.Workspace();
        final fr.claudegateway.atelier.AtelierChatService service;
        private final List<fr.claudegateway.atelier.AtelierMessage> history = new java.util.ArrayList<>();
        private final fr.claudegateway.runner.exec.RunnerToolGateway runner =
                org.mockito.Mockito.mock(fr.claudegateway.runner.exec.RunnerToolGateway.class);
        private final java.util.concurrent.atomic.AtomicLong clock = new java.util.concurrent.atomic.AtomicLong();

        Thread() {
            this(UUID.randomUUID(), UUID.randomUUID());
        }

        Thread(UUID userId, UUID workspaceId) {
            this.userId = userId;
            this.workspaceId = workspaceId;
            fr.claudegateway.atelier.WorkspaceService workspaceService =
                    org.mockito.Mockito.mock(fr.claudegateway.atelier.WorkspaceService.class);
            fr.claudegateway.atelier.AtelierMessageRepository repository =
                    org.mockito.Mockito.mock(fr.claudegateway.atelier.AtelierMessageRepository.class);
            fr.claudegateway.byok.ByokKeyService byok = org.mockito.Mockito.mock(fr.claudegateway.byok.ByokKeyService.class);
            fr.claudegateway.quota.QuotaService quota = org.mockito.Mockito.mock(fr.claudegateway.quota.QuotaService.class);
            fr.claudegateway.runner.exec.RunnerConfirmationGate gate =
                    org.mockito.Mockito.mock(fr.claudegateway.runner.exec.RunnerConfirmationGate.class);
            fr.claudegateway.runner.host.RunnerHostService hosts =
                    org.mockito.Mockito.mock(fr.claudegateway.runner.host.RunnerHostService.class);
            fr.claudegateway.git.GitTokenService gitTokens = org.mockito.Mockito.mock(fr.claudegateway.git.GitTokenService.class);
            fr.claudegateway.git.GitHubClient gitHub = org.mockito.Mockito.mock(fr.claudegateway.git.GitHubClient.class);
            service = new fr.claudegateway.atelier.AtelierChatService(workspaceService, repository,
                    (fr.claudegateway.agent.AiAgentProvider) provider, byok, quota,
                    new fr.claudegateway.atelier.git.GitWorkspaceService(workspaceService, gitTokens, gitHub,
                            new fr.claudegateway.git.GitProperties(null, null, null, null, null, null)),
                    runner, org.mockito.Mockito.mock(fr.claudegateway.runner.channel.RunnerCallDispatcher.class),
                    gate, org.mockito.Mockito.mock(fr.claudegateway.runner.audit.RunnerAuditService.class),
                    fr.claudegateway.runner.relay.RunnerRelayBroadcaster.disabled(), hosts,
                    new fr.claudegateway.atelier.AtelierProperties(null, null, null, null, null, null, null, null,
                            null, null, null, null, true));
            service.setTurnMeasureWriter(writer);

            workspace.setId(workspaceId);
            workspace.setUserId(userId);
            workspace.setHostId(hostId);
            workspace.setProjectPath("projet");
            workspace.setSource(fr.claudegateway.atelier.WorkspaceSource.ARCHIVE);
            workspace.setExecutionTarget(fr.claudegateway.atelier.WorkspaceExecutionTarget.RUNNER);
            workspace.setAgentAskBeforeBash(false);
            org.mockito.Mockito.when(workspaceService.requireOwned(userId, workspaceId)).thenReturn(workspace);
            org.mockito.Mockito.when(hosts.declaredCapabilities(hostId)).thenReturn(java.util.Set.of("files", "bash"));
            org.mockito.Mockito.when(gate.await(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                    org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any())).thenAnswer(inv -> {
                        inv.getArgument(3, Runnable.class).run();
                        return new fr.claudegateway.runner.exec.RunnerConfirmationGate.Outcome(
                                fr.claudegateway.runner.exec.RunnerConfirmationGate.Decision.ALLOW, null);
                    });
            org.mockito.Mockito.when(byok.resolveActiveApiKey(userId)).thenReturn(java.util.Optional.empty());
            org.mockito.Mockito.when(quota.currentUsage(userId)).thenReturn(
                    new fr.claudegateway.quota.UsageSnapshot(0L, 12_000_000L, 12_000_000L, null, null));
            org.mockito.Mockito.when(repository.findByWorkspaceIdAndUserIdOrderByCreatedAtAsc(workspaceId, userId))
                    .thenAnswer(inv -> List.copyOf(history));
            org.mockito.Mockito.when(repository.save(org.mockito.ArgumentMatchers.any(
                    fr.claudegateway.atelier.AtelierMessage.class))).thenAnswer(inv -> {
                        fr.claudegateway.atelier.AtelierMessage saved = inv.getArgument(0);
                        if (saved.getId() == null) {
                            saved.setId(UUID.randomUUID());
                            history.add(saved);
                        }
                        return saved;
                    });
        }

        void bashReturns(String output) {
            org.mockito.Mockito.when(runner.bash(org.mockito.ArgumentMatchers.any(),
                    org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                    org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyLong(),
                    org.mockito.ArgumentMatchers.any()))
                    .thenReturn(new fr.claudegateway.runner.channel.RunnerCallResult(true, "", false, 0, 12L, null,
                            null, null, output, false));
        }

        void chat(Integer chantier, String text) {
            service.chat(userId, workspaceId, chantier, text, null, false, List.of());
            // Les mesures se suivent dans le temps, même au sein d'une milliseconde.
            jdbcTemplate.update("UPDATE atelier_turn_measures SET occurred_at = ? WHERE user_id = ? "
                    + "AND occurred_at > ?", java.sql.Timestamp.from(Instant.parse("2026-01-01T00:00:00Z")
                            .plusSeconds(clock.incrementAndGet())), userId,
                    java.sql.Timestamp.from(Instant.parse("2026-06-01T00:00:00Z")));
        }

        /** Longueur du {@code n}-ième résultat d'outil tel que le tour l'a envoyé. */
        long sentToolResultLength(int n) {
            int seen = 0;
            for (List<fr.claudegateway.agent.AgentMessage> request : provider.requestSnapshots) {
                for (fr.claudegateway.agent.AgentMessage message : request) {
                    for (fr.claudegateway.agent.AgentContentBlock block : message.content()) {
                        if (block instanceof fr.claudegateway.agent.AgentContentBlock.ToolResult result
                                && seen++ == n) {
                            return result.content().length();
                        }
                    }
                }
            }
            throw new AssertionError("aucun résultat d'outil n°" + n);
        }

        List<Map<String, Object>> rows() {
            return jdbcTemplate.queryForList("SELECT * FROM atelier_turn_measures WHERE user_id = ? "
                    + "AND workspace_id = ? ORDER BY occurred_at", userId, workspaceId);
        }
    }

    private int count(UUID userId) {
        return jdbcTemplate.queryForObject(
                "SELECT count(*) FROM atelier_turn_measures WHERE user_id = ?", Integer.class, userId);
    }

    // ------------------------------------------------------------------ F-315 / SF-315-01

    @Test
    void theShortCacheWriteOfTheTurnIsMeasured() {
        UUID userId = UUID.randomUUID();
        TurnMeasure b = measure(userId, Instant.now());
        writer.write(new TurnMeasure(b.userId(), b.workspaceId(), null, b.model(), b.occurredAt(), b.durationMs(),
                b.iterations(), b.stopCause(), 1L, 1L, 1L, 1L, 1L, 1L, 1L, 15_000L, 0, 0, 0, null, null, null, null,
                14_000L));

        assertThat(jdbcTemplate.queryForObject("SELECT cache_write_short_tokens FROM atelier_turn_measures "
                + "WHERE user_id = ?", Long.class, userId)).isEqualTo(14_000L);
    }
}
