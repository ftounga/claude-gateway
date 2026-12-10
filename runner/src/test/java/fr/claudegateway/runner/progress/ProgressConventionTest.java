package fr.claudegateway.runner.progress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** La convention CG_PROGRESS (F-293 / SF-293-02) : lignes valides, invalides, partielles, fusion, OSC 9;4. */
class ProgressConventionTest {

    @Test
    void lignePleineEtPrefixe() {
        ProgressState p = ProgressConvention.parseLine(
                "CG_PROGRESS {\"name\":\"Audit AWS\",\"step\":\"IAM\",\"done\":12,\"total\":43,\"unit\":\"comptes\","
                        + "\"msg\":\"ok\",\"pid\":4242,\"log\":\"/tmp/a.log\"}").orElseThrow();
        assertEquals("Audit AWS", p.name());
        assertEquals("IAM", p.step());
        assertEquals(12.0, p.done());
        assertEquals(43.0, p.total());
        assertEquals("comptes", p.unit());
        assertEquals(4242L, p.pid());
        assertEquals("/tmp/a.log", p.log());
        assertNull(p.state());
    }

    @Test
    void lignesInvalidesIgnorees() {
        assertTrue(ProgressConvention.parseLine("pas du json").isEmpty());
        assertTrue(ProgressConvention.parseLine("{\"done\":").isEmpty());
        assertTrue(ProgressConvention.parseLine("[1,2]").isEmpty());
        assertTrue(ProgressConvention.parseLine("{}").isEmpty());
        assertTrue(ProgressConvention.parseLine(null).isEmpty());
        assertTrue(ProgressConvention.parseLine("{\"x\":1}").isEmpty(), "aucun champ connu");
    }

    @Test
    void champsMalTypesIgnoresUnAUn() {
        ProgressState p = ProgressConvention.parseLine(
                "{\"done\":-3,\"total\":\"43\",\"state\":\"bof\",\"pid\":\"abc\",\"exit\":\"2\",\"step\":\"  S3  \"}")
                .orElseThrow();
        assertNull(p.done());
        assertEquals(43.0, p.total());
        assertNull(p.state());
        assertNull(p.pid());
        assertEquals(2, p.exit());
        assertEquals("S3", p.step());
    }

    @Test
    void lesChampsSontBornes() {
        ProgressState p = ProgressConvention.parseLine("{\"name\":\"" + "n".repeat(200) + "\"}").orElseThrow();
        assertEquals(80, p.name().length());
    }

    @Test
    void sortieStandardExigeLePrefixe() {
        assertTrue(ProgressConvention.parseOutputLine("{\"done\":1}").isEmpty(),
                "une sortie JSON ordinaire n'est pas un signal");
        assertEquals(1.0, ProgressConvention.parseOutputLine("  CG_PROGRESS {\"done\":1}").orElseThrow().done());
    }

    @Test
    void fichierFusionneEtIgnoreLaDerniereLigneIncomplete() {
        String content = "{\"name\":\"Collecte\",\"total\":10,\"pid\":7}\n"
                + "ligne cassée\n"
                + "{\"done\":3,\"step\":\"A\"}\n"
                + "{\"done\":4,\"step\":\"B\"}\n"
                + "{\"done\":5,\"st";
        ProgressState p = ProgressConvention.parseContent(content);
        assertEquals("Collecte", p.name());
        assertEquals(10.0, p.total());
        assertEquals(4.0, p.done(), "la ligne partielle attend d'être complète");
        assertEquals("B", p.step());
        assertEquals(7L, p.pid());
        assertFalse(p.ended());
    }

    @Test
    void etatFinal() {
        ProgressState p = ProgressConvention.parseContent("{\"done\":10,\"total\":10}\n{\"state\":\"done\",\"exit\":0}\n");
        assertTrue(p.ended());
        assertEquals("done", p.state());
        assertEquals(0, p.exit());
        assertTrue(ProgressConvention.parseContent("{\"state\":\"FAILED\"}\n").ended());
    }

    @Test
    void contenuVideOuSansSautDeLigne() {
        assertTrue(ProgressConvention.parseContent("").empty());
        assertTrue(ProgressConvention.parseContent("{\"done\":1}").empty());
    }

    @Test
    void oscNeufQuatre() {
        ProgressState p = ProgressConvention.parseOsc("x\u001B]9;4;1;25\u0007y\u001B]9;4;1;40\u001B\\").orElseThrow();
        assertEquals(40.0, p.done());
        assertEquals(100.0, p.total());
        assertEquals("%", p.unit());
        assertTrue(ProgressConvention.parseOsc("sans séquence").isEmpty());
        assertTrue(ProgressConvention.parseOsc("\u001B]9;4;3\u0007").isEmpty(), "indéterminé : aucun pourcentage");
    }
}
