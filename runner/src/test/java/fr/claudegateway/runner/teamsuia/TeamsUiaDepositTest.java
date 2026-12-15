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
    private static class Fake implements TeamsUiaUnread.Scripts {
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

        // Un groupe introuvable : jamais d'annuaire, la liste (vide) est rendue.
        Fake other = new Fake();
        ObjectNode none = new TeamsUiaDeposit(other, MAPPER).deposit(request("Équipe Sécurité"));
        assertEquals("choose", none.path("status").asText());
        assertEquals(0, none.path("candidates").size());
        assertEquals(List.of(TeamsUiaUnread.LIST_SCRIPT), other.calls);
    }

    // ------------------------------------------------------------------ SF-303-03 : l'annuaire

    /** Une personne de l'annuaire (formes mesurées le 15/12, noms fictifs). */
    private static ObjectNode opened(String mode, String title, String tag) {
        ObjectNode o = MAPPER.createObjectNode().put("status", "opened").put("mode", mode)
                .put("display", "SAULNIER Fabien").put("option", "SAULNIER Fabien, (FABIEN.SAULNIER) Director")
                .put("title", title).put("ms", 9000);
        o.put("tag", tag);
        return o;
    }

    private static Fake withDirectory(JsonNode directory) {
        Fake fake = new Fake() {
            @Override
            public JsonNode run(String script, ObjectNode p, long timeoutMs) {
                if (TeamsUiaDeposit.DIRECTORY_SCRIPT.equals(script)) {
                    calls.add(script);
                    params.add(p);
                    return directory;
                }
                return super.run(script, p, timeoutMs);
            }
        };
        fake.window = directory.path("title").asText("");
        return fake;
    }

    @Test
    void absenteDeLaListe_personneUniqueDeLAnnuaire_tetEATeteOuvertPuisDepot() throws Exception {
        Fake fake = withDirectory(opened("chat", "Conversation | SAULNIER Fabien | Microsoft Teams", ""));
        ObjectNode out = new TeamsUiaDeposit(fake, MAPPER).deposit(request("Fabien Saulnier"));

        assertEquals(List.of(TeamsUiaUnread.LIST_SCRIPT, TeamsUiaDeposit.DIRECTORY_SCRIPT,
                TeamsUiaDeposit.DEPOSIT_SCRIPT), fake.calls);
        ObjectNode dir = fake.params.get(1);
        assertEquals("Fabien Saulnier", dir.path("query").asText());
        assertEquals("[\"fabien\",\"saulnier\"]", dir.path("words").toString());
        assertTrue(dir.path("option").isMissingNode());
        ObjectNode deposit = fake.params.get(2);
        assertEquals("SAULNIER Fabien", deposit.path("label").asText());
        assertFalse(deposit.path("newChat").asBoolean(false));
        assertEquals("deposited", out.path("status").asText());
        assertEquals("SAULNIER Fabien", out.path("conversation").asText());
    }

    @Test
    void personneSansConversation_verifieeParLaPastille() throws Exception {
        Fake fake = withDirectory(opened("new", "Conversation | Nouveau message | Microsoft Teams",
                "SAULNIER Fabien (Edenred)"));
        new TeamsUiaDeposit(fake, MAPPER).deposit(request("Fabien Saulnier"));
        assertTrue(fake.params.get(2).path("newChat").asBoolean());
        assertEquals("SAULNIER Fabien", fake.params.get(2).path("label").asText());
    }

    @Test
    void pastilleOuTitreFaux_rienNEstDepose() {
        Fake fake = withDirectory(opened("new", "Conversation | Nouveau message | Microsoft Teams", "DURAND Paul"));
        TeamsUiaUnread.ScriptFailure failure = assertThrows(TeamsUiaUnread.ScriptFailure.class,
                () -> new TeamsUiaDeposit(fake, MAPPER).deposit(request("Fabien Saulnier")));
        assertEquals("title_mismatch", failure.code());
        assertFalse(fake.calls.contains(TeamsUiaDeposit.DEPOSIT_SCRIPT));

        ObjectNode other = opened("chat", "Conversation | SAULNIER Fabienne | Microsoft Teams", "");
        other.put("display", "SAULNIER Fabienne");
        Fake wrong = withDirectory(other);
        assertThrows(TeamsUiaUnread.ScriptFailure.class,
                () -> new TeamsUiaDeposit(wrong, MAPPER).deposit(request("Fabien Saulnier")));
        assertFalse(wrong.calls.contains(TeamsUiaDeposit.DEPOSIT_SCRIPT));
    }

    @Test
    void plusieursPersonnes_choixAnnuaireSansRienDeposer() throws Exception {
        ObjectNode many = MAPPER.createObjectNode().put("status", "choose").put("total", 2);
        many.putArray("options")
                .add(MAPPER.createObjectNode().put("name", "TOUNGA Franck (Consulting) (Vous), IT Security Analyst")
                        .put("display", "TOUNGA Franck"))
                .add(MAPPER.createObjectNode().put("name", "TOUNGA Franck (Consulting) (Az), IT Security Analyst")
                        .put("display", "TOUNGA Franck"));
        Fake fake = withDirectory(many);
        ObjectNode out = new TeamsUiaDeposit(fake, MAPPER).deposit(request("Franck Tounga"));

        assertEquals("choose", out.path("status").asText());
        assertEquals("directory", out.path("source").asText());
        assertEquals(2, out.path("candidates").size());
        JsonNode first = out.path("candidates").get(0);
        assertEquals("annuaire", first.path("type").asText());
        assertEquals("annuaire:TOUNGA Franck (Consulting) (Vous), IT Security Analyst", first.path("aid").asText());
        assertFalse(fake.calls.contains(TeamsUiaDeposit.DEPOSIT_SCRIPT));
    }

    @Test
    void choixAnnuaireDeLUtilisateur_optionExacteTransmiseSansRelireLaListe() throws Exception {
        Fake fake = withDirectory(opened("chat", "Conversation | SAULNIER Fabien | Microsoft Teams", ""));
        ObjectNode r = request("Fabien Saulnier");
        r.put("aid", "annuaire:SAULNIER Fabien, (FABIEN.SAULNIER) Director");
        r.put("label", "SAULNIER Fabien, (FABIEN.SAULNIER) Director");
        new TeamsUiaDeposit(fake, MAPPER).deposit(r);

        assertEquals(List.of(TeamsUiaDeposit.DIRECTORY_SCRIPT, TeamsUiaDeposit.DEPOSIT_SCRIPT), fake.calls);
        assertEquals("SAULNIER Fabien, (FABIEN.SAULNIER) Director", fake.params.get(0).path("option").asText());
    }

    @Test
    void personneIntrouvableDansLAnnuaire_refusClair() {
        Fake fake = withDirectory(MAPPER.createObjectNode().put("status", "none").put("seen", 4));
        TeamsUiaUnread.Refused refused = assertThrows(TeamsUiaUnread.Refused.class,
                () -> new TeamsUiaDeposit(fake, MAPPER).deposit(request("Zahi Benali")));
        assertEquals("not_in_directory", refused.code());
        assertTrue(refused.getMessage().contains("introuvable dans l'annuaire Teams"));
        assertFalse(fake.calls.contains(TeamsUiaDeposit.DEPOSIT_SCRIPT));
    }

    @Test
    void ressembleAUnePersonne() {
        assertTrue(TeamsUiaDeposit.looksLikePerson("Fabien Saulnier"));
        assertTrue(TeamsUiaDeposit.looksLikePerson("SAULNIER Fabien"));
        assertTrue(TeamsUiaDeposit.looksLikePerson("Jean-Marc D'Almeida"));
        assertTrue(TeamsUiaDeposit.looksLikePerson("Mohammed Reda Benjilali"));
        assertFalse(TeamsUiaDeposit.looksLikePerson("Fabien"));
        assertFalse(TeamsUiaDeposit.looksLikePerson("Équipe Sécurité"));
        assertFalse(TeamsUiaDeposit.looksLikePerson("Projet Forge"));
        assertFalse(TeamsUiaDeposit.looksLikePerson("SECOPS-63184 NemesIIS"));
        assertFalse(TeamsUiaDeposit.looksLikePerson("Stream Vuln Mangt Alarm 4 tech"));
        assertFalse(TeamsUiaDeposit.looksLikePerson(""));
    }

    /** Le parcours annuaire n'envoie jamais : pas d'Entrée, pas d'« Envoyer », deux Invoke seulement. */
    @Test
    void leScriptAnnuaireNEnvoieJamais() throws Exception {
        String script = TeamsUiaTools.script(TeamsUiaDeposit.DIRECTORY_SCRIPT);
        assertTrue(script.contains("if (vk == 0x0D) throw"), "la frappe doit refuser la touche Entrée");
        String code = script.replaceAll("(?m)^\\s*#.*$", "").replaceAll("//[^\\n]*", "");
        assertFalse(code.contains("Envoyer"));
        assertFalse(code.matches("(?s).*\\{ENTER\\}.*|.*\\{~\\}.*|.*SendKeys.*"));
        assertFalse(code.contains("VK_RETURN"));
        assertFalse(code.replace("if (vk == 0x0D) throw", "").contains("0x0D"));
        assertFalse(code.contains("new-message-"), "la zone de message n'est jamais touchée");
        // « Nouveau message », puis UNE option de suggestion : rien d'autre n'est actionné.
        assertEquals(2, code.split("\\.Invoke\\(\\)", -1).length - 1);
        assertTrue(code.contains("people-picker-input"));
        assertTrue(code.contains("recipient-line-entry-"));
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
