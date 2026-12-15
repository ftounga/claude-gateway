package fr.claudegateway.teamsuia;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import fr.claudegateway.atelier.AtelierMessage;
import fr.claudegateway.atelier.AtelierMessageRepository;
import fr.claudegateway.atelier.Workspace;
import fr.claudegateway.atelier.WorkspaceExecutionTarget;
import fr.claudegateway.atelier.WorkspaceService;

/** F-303 / SF-303-01 — « Déposer dans Teams » : ce qui part au poste est lu dans la réponse persistée. */
class TeamsUiaDepositServiceTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String REPLY = "Voici :\n\n```message\nÀ : Monica Dupont, @Paul Martin (Edenred)\n\n"
            + "Bonjour Monica,\n\n**Peux-tu** valider [la demande](https://x/ER1J-1) ?\n* compte de service\n"
            + "- droits `lecture`\n```\n\n```mail\nObjet : Forge\n\nBonjour\n```\n\n```message\nSalut l'équipe\n```\n";

    private final UUID userId = UUID.randomUUID();
    private final UUID workspaceId = UUID.randomUUID();
    private final UUID hostId = UUID.randomUUID();
    private final UUID messageId = UUID.randomUUID();
    private WorkspaceService workspaces;
    private AtelierMessageRepository messages;
    private TeamsUiaService teamsUia;
    private TeamsUiaDepositService service;

    @BeforeEach
    void setUp() {
        workspaces = mock(WorkspaceService.class);
        messages = mock(AtelierMessageRepository.class);
        teamsUia = mock(TeamsUiaService.class);
        service = new TeamsUiaDepositService(workspaces, messages, teamsUia, MAPPER);
        when(workspaces.requireOwned(userId, workspaceId)).thenReturn(Workspace.builder().id(workspaceId)
                .userId(userId).hostId(hostId).executionTarget(WorkspaceExecutionTarget.RUNNER).build());
        AtelierMessage reply = AtelierMessage.builder().id(messageId).workspaceId(workspaceId).userId(userId)
                .role("ASSISTANT").content(REPLY).build();
        when(messages.findByWorkspaceIdAndUserIdAndIdIn(workspaceId, userId, List.of(messageId)))
                .thenReturn(List.of(reply));
    }

    private ObjectNode deposited(boolean paulResolved) {
        ObjectNode out = MAPPER.createObjectNode().put("status", "deposited").put("conversation", "DUPONT Monica")
                .put("deposited", true);
        out.putArray("mentions").addObject().put("name", "Monica Dupont").put("resolved", true);
        ((com.fasterxml.jackson.databind.node.ArrayNode) out.get("mentions")).addObject().put("name", "Paul Martin")
                .put("resolved", paulResolved).put("reason", "personne absente des suggestions");
        return out;
    }

    @Test
    void leTexteLeDestinataireEtLesMentionsSontLusDansLaReponse() {
        when(teamsUia.deposit(eq(userId), eq(hostId), any())).thenReturn(deposited(true));

        TeamsUiaDepositService.DepositResult result = service.deposit(userId, workspaceId, messageId, 0, null, null);

        ArgumentCaptor<JsonNode> input = ArgumentCaptor.forClass(JsonNode.class);
        verify(teamsUia).deposit(eq(userId), eq(hostId), input.capture());
        assertThat(input.getValue().path("recipient").asText()).isEqualTo("Monica Dupont");
        assertThat(input.getValue().has("aid")).isFalse();
        assertThat(input.getValue().path("text").asText()).isEqualTo("Bonjour Monica,\n\nPeux-tu valider la demande"
                + " (https://x/ER1J-1) ?\n- compte de service\n- droits lecture");
        assertThat(input.getValue().path("mentions")).extracting(m -> m.path("name").asText())
                .containsExactly("Monica Dupont", "Paul Martin");
        assertThat(result.status()).isEqualTo("DEPOSITED");
        assertThat(result.message())
                .isEqualTo("Déposé dans la conversation « DUPONT Monica » : relisez et appuyez sur Entrée dans Teams.");
    }

    @Test
    void uneMentionNonResolueEstDite() {
        when(teamsUia.deposit(eq(userId), eq(hostId), any())).thenReturn(deposited(false));
        assertThat(service.deposit(userId, workspaceId, messageId, 0, null, null).message())
                .endsWith(" @Paul Martin non résolue, à ajouter à la main.");
    }

    @Test
    void ambiguListeProposee_puisLeChoixEstTransmis() {
        ObjectNode choose = MAPPER.createObjectNode().put("status", "choose");
        choose.putArray("candidates").addObject().put("label", "DUPONT Monica").put("type", "person").put("aid", "p1");
        when(teamsUia.deposit(eq(userId), eq(hostId), any())).thenReturn(choose);

        TeamsUiaDepositService.DepositResult result = service.deposit(userId, workspaceId, messageId, 0, null, null);
        assertThat(result.status()).isEqualTo("CHOOSE");
        assertThat(result.candidates()).containsExactly(
                new TeamsUiaDepositService.Candidate("DUPONT Monica", "person", "p1"));

        when(teamsUia.deposit(eq(userId), eq(hostId), any())).thenReturn(deposited(true));
        service.deposit(userId, workspaceId, messageId, 0, "p1", "DUPONT Monica");
        ArgumentCaptor<JsonNode> input = ArgumentCaptor.forClass(JsonNode.class);
        verify(teamsUia, org.mockito.Mockito.times(2)).deposit(eq(userId), eq(hostId), input.capture());
        assertThat(input.getValue().path("aid").asText()).isEqualTo("p1");
        assertThat(input.getValue().path("label").asText()).isEqualTo("DUPONT Monica");
    }

    /** SF-303-03 : le choix vient de l'annuaire, ou rien ne correspond (groupe à ouvrir une fois dans Teams). */
    @Test
    void choixAnnuaire_ouRienPourUnGroupe_messagesUtiles() {
        ObjectNode directory = MAPPER.createObjectNode().put("status", "choose").put("source", "directory");
        directory.putArray("candidates").addObject().put("label", "SAULNIER Fabien, Director").put("type", "annuaire")
                .put("aid", "annuaire:SAULNIER Fabien, Director");
        when(teamsUia.deposit(eq(userId), eq(hostId), any())).thenReturn(directory);
        TeamsUiaDepositService.DepositResult result = service.deposit(userId, workspaceId, messageId, 0, null, null);
        assertThat(result.status()).isEqualTo("CHOOSE");
        assertThat(result.message()).startsWith("Plusieurs personnes de l'annuaire Teams correspondent à");
        assertThat(result.candidates().get(0).aid()).isEqualTo("annuaire:SAULNIER Fabien, Director");

        ObjectNode none = MAPPER.createObjectNode().put("status", "choose");
        none.putArray("candidates");
        when(teamsUia.deposit(eq(userId), eq(hostId), any())).thenReturn(none);
        assertThat(service.deposit(userId, workspaceId, messageId, 0, null, null).message())
                .endsWith(". Ouvrez la conversation dans Teams une fois, puis réessayez.");
    }

    @Test
    void sansDestinataire_unMail_ouUnMessageDAutrui_rienNePartAuPoste() {
        assertThatThrownBy(() -> service.deposit(userId, workspaceId, messageId, 2, null, null))
                .isInstanceOf(TeamsUiaException.class).hasMessage(TeamsUiaDepositService.NO_RECIPIENT);
        assertThatThrownBy(() -> service.deposit(userId, workspaceId, messageId, 1, null, null))
                .isInstanceOf(TeamsUiaException.class).hasMessage(TeamsUiaDepositService.NOT_A_MESSAGE);
        assertThatThrownBy(() -> service.deposit(userId, workspaceId, messageId, 9, null, null))
                .isInstanceOf(TeamsUiaCollectionNotFoundException.class);
        UUID other = UUID.randomUUID();
        when(messages.findByWorkspaceIdAndUserIdAndIdIn(workspaceId, userId, List.of(other))).thenReturn(List.of());
        assertThatThrownBy(() -> service.deposit(userId, workspaceId, other, 0, null, null))
                .isInstanceOf(TeamsUiaCollectionNotFoundException.class);
        verify(teamsUia, never()).deposit(any(), any(), any());
    }

    @Test
    void nomsEtTexteBrut() {
        assertThat(TeamsUiaDepositService.names("Monica Dupont; Paul et Léa (RH), Monica Dupont"))
                .containsExactly("Monica Dupont", "Paul", "Léa");
        assertThat(TeamsUiaDepositService.names(null)).isEmpty();
        assertThat(TeamsUiaDepositService.plain("**Gras** et *italique*, ~~barré~~, un_identifiant_ reste."))
                .isEqualTo("Gras et italique, barré, un_identifiant_ reste.");
    }
}
