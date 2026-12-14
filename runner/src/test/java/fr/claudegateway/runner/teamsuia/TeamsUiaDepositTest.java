package fr.claudegateway.runner.teamsuia;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * F-303 / SF-303-01 — déposer un brouillon dans Teams : trouver la conversation sans deviner, l'ouvrir, vérifier le
 * titre, déposer ; et la garantie « jamais envoyé » portée par le script.
 */
class TeamsUiaDepositTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** Le panneau (forme mesurée le 14/12, noms fictifs). */
    private static ObjectNode panel() {
        ObjectNode raw = MAPPER.createObjectNode();
        raw.put("window", "Conversation | MARTIN Emma | Microsoft Teams");
        ArrayNode items = raw.putArray("items");
        item(items, "Conversations", "s", 0);
        item(items, "Conversation instantanée DUPONT Monica (Consulting) Disponible", "p1", 2);
        item(items, "Conversation instantanée MARTIN Emma En communication", "p2", 2);
        item(items, "Conversation de groupe Projet Forge - DUPONT Monica, MARTIN Emma", "g1", 2);
        item(items, "Conversation instantanée DURAND Paul", "p3", 2);
        item(items, "Conversation instantanée DURAND Paula", "p4", 2);
        item(items, "Conversation instantanée MOREAU Léa", "p5", 2);
        item(items, "Conversation instantanée MOREAU Lea (Edenred)", "p6", 2);
        return raw;
    }

    private static void item(ArrayNode items, String name, String aid, int depth) {
        ObjectNode n = items.addObject();
        n.put("n", name);
        n.put("a", aid);
        n.put("d", depth);
        n.put("o", false);
    }

    /** Les scripts simulés, et l'ordre de leurs appels. */
    private static final class Fake implements TeamsUiaUnread.Scripts {
        final List<String> calls = new ArrayList<>();
        final List<ObjectNode> params = new ArrayList<>();
        String window = "Conversation | DUPONT Monica (Consulting) | Microsoft Teams";

        @Override
        public JsonNode run(String script, ObjectNode p, long timeoutMs) {
            calls.add(script);
            params.add(p);
            if (TeamsUiaUnread.LIST_SCRIPT.equals(script)) {
                return panel();
            }
            if (TeamsUiaUnread.SELECT_SCRIPT.equals(script)) {
                return MAPPER.createObjectNode().put("title", window).put("changed", true);
            }
            ObjectNode out = MAPPER.createObjectNode().put("title", window).put("deposited", true).put("ms", 4200);
            out.putArray("mentions").addObject().put("name", "Monica Dupont").put("resolved", true);
            return out;
        }
    }

    private static ObjectNode request(String recipient) {
        ObjectNode r = MAPPER.createObjectNode();
        r.put("recipient", recipient);
        r.put("text", "Bonjour Monica,\npeux-tu valider l'accès ?");
        r.putArray("mentions").addObject().put("name", "Monica Dupont");
        return r;
    }

    @Test
    void uneSeulePersonne_ouverteVerifieeEtDeposee() throws Exception {
        Fake fake = new Fake();
        ObjectNode out = new TeamsUiaDeposit(fake, MAPPER).deposit(request("Monica Dupont"));

        assertEquals(List.of(TeamsUiaUnread.LIST_SCRIPT, TeamsUiaUnread.SELECT_SCRIPT, TeamsUiaDeposit.DEPOSIT_SCRIPT),
                fake.calls);
        assertEquals("p1", fake.params.get(1).path("aid").asText()); // le tête-à-tête, pas le groupe
        ObjectNode deposit = fake.params.get(2);
        assertEquals("DUPONT Monica (Consulting)", deposit.path("label").asText());
        assertEquals("Monica", deposit.path("mentions").get(0).path("query").asText());
        assertEquals("deposited", out.path("status").asText());
        assertTrue(out.path("deposited").asBoolean());
        assertTrue(out.path("mentions").get(0).path("resolved").asBoolean());
    }

    @Test
    void ambiguOuIntrouvable_laListeEstProposeeSansRienOuvrir() throws Exception {
        Fake fake = new Fake();
        ObjectNode two = new TeamsUiaDeposit(fake, MAPPER).deposit(request("Léa Moreau"));
        assertEquals("choose", two.path("status").asText());
        assertEquals(2, two.path("candidates").size());
        assertEquals(List.of(TeamsUiaUnread.LIST_SCRIPT), fake.calls); // aucune sélection, aucun dépôt

        Fake other = new Fake();
        ObjectNode none = new TeamsUiaDeposit(other, MAPPER).deposit(request("Zahi Benali"));
        assertEquals("choose", none.path("status").asText());
        assertEquals(0, none.path("candidates").size());
        assertEquals(List.of(TeamsUiaUnread.LIST_SCRIPT), other.calls);
    }

    @Test
    void motsEntiers_PaulNEstPasPaula() {
        List<TeamsUiaUnread.Entry> conversations = TeamsUiaUnread.classify("", List.of(
                new TeamsUiaUnread.Item("Conversations", "s", 0, false),
                new TeamsUiaUnread.Item("Conversation instantanée DURAND Paul", "p3", 2, false),
                new TeamsUiaUnread.Item("Conversation instantanée DURAND Paula", "p4", 2, false))).conversations();
        assertEquals(List.of("p3"), TeamsUiaDeposit.match(conversations, "Paul Durand").stream()
                .map(TeamsUiaUnread.Entry::aid).toList());
    }

    @Test
    void choixDeLUtilisateur_ouvertParSonIdentifiant() throws Exception {
        Fake fake = new Fake();
        ObjectNode r = request("Léa Moreau");
        r.put("aid", "p6");
        r.put("label", "MOREAU Lea (Edenred)");
        fake.window = "Conversation | MOREAU Lea (Edenred) | Microsoft Teams";
        new TeamsUiaDeposit(fake, MAPPER).deposit(r);
        assertEquals(List.of(TeamsUiaUnread.SELECT_SCRIPT, TeamsUiaDeposit.DEPOSIT_SCRIPT), fake.calls);
        assertEquals("p6", fake.params.get(0).path("aid").asText());
    }

    @Test
    void mauvaiseConversationALEcran_rienNEstDepose() {
        Fake fake = new Fake();
        fake.window = "Conversation | MARTIN Emma | Microsoft Teams";
        TeamsUiaUnread.ScriptFailure failure = assertThrows(TeamsUiaUnread.ScriptFailure.class,
                () -> new TeamsUiaDeposit(fake, MAPPER).deposit(request("Monica Dupont")));
        assertEquals("title_mismatch", failure.code());
        assertFalse(fake.calls.contains(TeamsUiaDeposit.DEPOSIT_SCRIPT));
    }

    @Test
    void texteVideRefuse() {
        ObjectNode r = request("Monica Dupont");
        r.put("text", "  ");
        assertThrows(TeamsUiaUnread.Refused.class, () -> new TeamsUiaDeposit(new Fake(), MAPPER).deposit(r));
    }

    /** La garantie « jamais envoyé » : ni Entrée ni bouton Envoyer dans le script ; la frappe refuse Entrée. */
    @Test
    void leScriptNEnvoieJamais() throws Exception {
        String script = TeamsUiaTools.script(TeamsUiaDeposit.DEPOSIT_SCRIPT);
        assertTrue(script.contains("if (vk == 0x0D) throw"), "la frappe doit refuser la touche Entrée");
        String code = script.replaceAll("(?m)^\\s*#.*$", "").replaceAll("//[^\\n]*", "");
        assertFalse(code.contains("Envoyer"), "le script ne doit jamais chercher le bouton Envoyer");
        assertFalse(code.matches("(?s).*\\{ENTER\\}.*|.*\\{~\\}.*|.*SendKeys.*"), "aucune frappe SendKeys");
        assertFalse(code.contains("VK_RETURN"));
        assertFalse(code.replace("if (vk == 0x0D) throw", "").contains("0x0D"));
        assertFalse(code.contains("SetValue("), "SetValue est sans effet (mesure F-299)");
        // Seule une option de la liste des suggestions est actionnée.
        assertEquals(1, code.split("\\.Invoke\\(\\)", -1).length - 1);
        assertTrue(code.contains("autocomplete-picker-list"));
    }

    @Test
    void outilRouteEtCapacite() {
        assertTrue(TeamsUiaTools.handles(TeamsUiaTools.DEPOSIT));
        assertEquals("teams-uia-deposit", TeamsUiaTools.CAPABILITY_DEPOSIT);
        assertEquals("Monica", TeamsUiaDeposit.queryOf("Monica Dupont"));
        assertEquals("DUPONT", TeamsUiaDeposit.queryOf("DUPONT Monica"));
    }
}
