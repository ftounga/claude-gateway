package fr.claudegateway.atelier.journey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import fr.claudegateway.atelier.Workspace;

/**
 * F-295 / SF-295-01 — <b>le chantier à la demande</b> : hors demande explicite, une proposition sans motif LONG ou
 * RISQUE est refusée et rien n'est posé ; une demande explicite ouvre le chantier sans motif.
 */
class JourneyToolExecutorMotifTest {

    private final SubjectJourneyService service = mock(SubjectJourneyService.class);
    private final JourneyToolExecutor executor = new JourneyToolExecutor(service);
    private final UUID userId = UUID.randomUUID();
    private final Workspace workspace = Workspace.builder().id(UUID.randomUUID()).userId(userId).build();

    private JourneyToolExecutor.Outcome propose(String json, JourneyToolExecutor.TurnContext turn) throws Exception {
        JsonNode input = new ObjectMapper().readTree(json);
        return executor.execute(userId, workspace, JourneyToolCatalog.PROPOSE_GUIDED, input, turn);
    }

    @Test
    @DisplayName("demande courante (aucun motif) → refus, aucune proposition posée")
    void ordinaryRequestIsNotProposed() throws Exception {
        JourneyToolExecutor.Outcome out = propose("{\"reason\":\"Corriger le libellé du bouton\"}",
                JourneyToolExecutor.TurnContext.ofUser(List.of("corrige le libellé du bouton")));
        assertThat(out.error()).isTrue();
        assertThat(out.content()).startsWith("Pas de chantier pour une demande courante")
                .contains("fais la demande directement").contains("vérifie ce que tu as fait");
        verify(service, never()).proposeGuided(any(), any(), anyString(), any(), any());
        verify(service, never()).openOnUserWords(any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("motif inconnu → même refus")
    void unknownMotifIsRefused() throws Exception {
        assertThat(propose("{\"reason\":\"x\",\"motif\":\"COURT\"}", JourneyToolExecutor.TurnContext.UNKNOWN).error())
                .isTrue();
        assertThat(propose("{\"reason\":\"x\",\"motif\":\"  \"}", JourneyToolExecutor.TurnContext.UNKNOWN).error())
                .isTrue();
        verify(service, never()).proposeGuided(any(), any(), anyString(), any(), any());
    }

    @Test
    @DisplayName("travail risqué ou long → proposition posée, motif transmis (accents et casse tolérés)")
    void riskyOrLongIsProposed() throws Exception {
        when(service.proposeGuided(any(), any(), anyString(), any(), any()))
                .thenReturn(SubjectJourneyService.ProposalOutcome.PROPOSED);
        JourneyToolExecutor.Outcome risky = propose("{\"reason\":\"Purge des index en prod\",\"motif\":\"risqué\"}",
                JourneyToolExecutor.TurnContext.UNKNOWN);
        assertThat(risky.error()).isFalse();
        assertThat(risky.content()).contains("[Passer en guidé]");
        verify(service).proposeGuided(eq(userId), eq(workspace.getId()), eq("Purge des index en prod"), any(),
                eq(JourneyToolCatalog.MOTIF_RISQUE));
        assertThat(propose("{\"reason\":\"Migration sur trois semaines\",\"motif\":\"long\"}",
                JourneyToolExecutor.TurnContext.UNKNOWN).error()).isFalse();
        verify(service).proposeGuided(eq(userId), eq(workspace.getId()), eq("Migration sur trois semaines"), any(),
                eq(JourneyToolCatalog.MOTIF_LONG));
    }

    @Test
    @DisplayName("demande explicite (mots cités dans ce tour) → chantier ouvert, motif non exigé")
    void explicitRequestOpensWithoutMotif() throws Exception {
        when(service.openOnUserWords(any(), any(), anyString(), any(), anyString()))
                .thenReturn(new SubjectJourneyService.OpenOnWords(true, 3, "Refonte du menu"));
        JourneyToolExecutor.Outcome out = propose("{\"reason\":\"Refonte du menu\",\"user_words\":\"ouvre un chantier\"}",
                JourneyToolExecutor.TurnContext.ofUser(List.of("ouvre un chantier pour la refonte du menu")));
        assertThat(out.error()).isFalse();
        assertThat(out.content()).startsWith("Chantier 3 ouvert sur la demande de l'utilisateur");
        verify(service, never()).proposeGuided(any(), any(), anyString(), any(), any());
    }

    @Test
    @DisplayName("citation refusée et sans motif → ni ouverture ni proposition, les deux raisons dites")
    void refusedQuoteWithoutMotif() throws Exception {
        JourneyToolExecutor.Outcome out = propose("{\"reason\":\"x\",\"user_words\":\"ouvre un chantier\"}",
                JourneyToolExecutor.TurnContext.ofUser(List.of("qu'en penses-tu ?")));
        assertThat(out.error()).isTrue();
        assertThat(out.content()).startsWith("Chantier NON ouvert").contains("ne figurent pas")
                .contains("Pas de chantier pour une demande courante");
        verify(service, never()).openOnUserWords(any(), any(), any(), any(), any());
        verify(service, never()).proposeGuided(any(), any(), anyString(), any(), any());
    }

    @Test
    @DisplayName("normalisation du motif")
    void motifNormalisation() {
        assertThat(JourneyToolExecutor.motifOf(" Risque ")).isEqualTo("RISQUE");
        assertThat(JourneyToolExecutor.motifOf("RISQUÉ")).isEqualTo("RISQUE");
        assertThat(JourneyToolExecutor.motifOf("long")).isEqualTo("LONG");
        assertThat(JourneyToolExecutor.motifOf("urgent")).isNull();
        assertThat(JourneyToolExecutor.motifOf(null)).isNull();
    }
}
