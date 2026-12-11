package fr.claudegateway.office;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;

/** F-297 / SF-297-01 — la modification chirurgicale d'un classeur existant. */
class XlsxSurgeryTest {

    private static final JsonNodeFactory J = JsonNodeFactory.instance;

    private static String part(byte[] xlsx, String name) {
        return new String(XlsxSurgery.unzip(xlsx).get(name), StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("CA1/CA4 — écrire deux cellules : diff avant/après, valeurs relues, seules feuille + workbook changent")
    void setCellsIsSurgical() {
        byte[] source = RichWorkbookFixture.build();
        XlsxSurgery.Result result = XlsxSurgery.edit(source, List.of(
                new XlsxSurgery.CellEdit("Groupe", "B2", J.numberNode(1350.75)),
                new XlsxSurgery.CellEdit("groupe", "A3", J.textNode("Edenred Brasil & Co <SA>"))), List.of());

        assertThat(result.changes()).containsExactly(
                new XlsxSurgery.Change("Groupe", "B2", "1200.5", "1350.75"),
                new XlsxSurgery.Change("Groupe", "A3", "Edenred Brésil", "Edenred Brasil & Co <SA>"));
        assertThat(result.changedParts()).containsExactlyInAnyOrder("xl/worksheets/sheet1.xml", "xl/workbook.xml");
        assertThat(result.unchangedParts()).isEqualTo(result.totalParts() - 2);

        String sheet = part(result.bytes(), "xl/worksheets/sheet1.xml");
        // Le style est gardé, le texte est en chaîne en ligne, échappé.
        assertThat(sheet).contains("<c r=\"B2\" s=\"2\"><v>1350.75</v></c>")
                .contains("<c r=\"A3\" t=\"inlineStr\"><is><t xml:space=\"preserve\">Edenred Brasil &amp; Co &lt;SA&gt;</t></is></c>");
        // Le reste de la feuille est recopié tel quel : validations simples et x14, dessin, vues, formules.
        String original = part(source, "xl/worksheets/sheet1.xml");
        assertThat(sheet.replace("<c r=\"B2\" s=\"2\"><v>1350.75</v></c>", "<c r=\"B2\" s=\"2\"><v>1200.5</v></c>")
                .replace("<c r=\"A3\" t=\"inlineStr\"><is><t xml:space=\"preserve\">Edenred Brasil &amp; Co &lt;SA&gt;</t></is></c>",
                        "<c r=\"A3\" t=\"s\"><v>3</v></c>"))
                .isEqualTo(original);
        assertThat(part(result.bytes(), "xl/workbook.xml")).contains("<calcPr calcId=\"191029\" fullCalcOnLoad=\"1\"/>");
        // La chaîne de calcul reste : aucune formule n'a été écrasée.
        assertThat(XlsxSurgery.unzip(result.bytes())).containsKey("xl/calcChain.xml");
    }

    @Test
    @DisplayName("CA2 — étiquette, propriétés, commentaires, tableau croisé, styles, chaînes : à l'octet près")
    void everythingElseIsByteIdentical() {
        byte[] source = RichWorkbookFixture.build();
        XlsxSurgery.Result result = XlsxSurgery.edit(source, List.of(
                new XlsxSurgery.CellEdit(null, "B3", J.numberNode(900))), List.of());
        Map<String, byte[]> before = XlsxSurgery.unzip(source);
        Map<String, byte[]> after = XlsxSurgery.unzip(result.bytes());
        assertThat(after.keySet()).containsExactlyElementsOf(before.keySet());
        for (String name : List.of("docMetadata/LabelInfo.xml", "docProps/custom.xml", "xl/comments1.xml",
                "xl/drawings/vmlDrawing1.vml", "xl/pivotTables/pivotTable1.xml",
                "xl/pivotCache/pivotCacheDefinition1.xml", "xl/styles.xml", "xl/sharedStrings.xml",
                "xl/tables/table1.xml", "xl/worksheets/sheet2.xml", "[Content_Types].xml")) {
            assertThat(after.get(name)).as(name).isEqualTo(before.get(name));
        }
    }

    @Test
    @DisplayName("écraser une formule retire calcChain (relation + type de contenu) ; « =… » écrit une formule")
    void overwritingFormulaDropsCalcChain() {
        XlsxSurgery.Result result = XlsxSurgery.edit(RichWorkbookFixture.build(), List.of(
                new XlsxSurgery.CellEdit("Groupe", "C2", J.numberNode(5)),
                new XlsxSurgery.CellEdit("Groupe", "D2", J.textNode("=B2+B3"))), List.of());
        Map<String, byte[]> after = XlsxSurgery.unzip(result.bytes());
        assertThat(after).doesNotContainKey("xl/calcChain.xml");
        assertThat(part(result.bytes(), "xl/_rels/workbook.xml.rels")).doesNotContain("calcChain");
        assertThat(part(result.bytes(), "[Content_Types].xml")).doesNotContain("calcChain");
        assertThat(result.changes().get(0).before()).isEqualTo("=B2*2 [2401]");
        assertThat(result.changes().get(1).after()).isEqualTo("=B2+B3");
        assertThat(part(result.bytes(), "xl/worksheets/sheet1.xml")).contains("<c r=\"D2\"><f>B2+B3</f></c>")
                .contains("<row r=\"2\" spans=\"1:4\"");
        assertThat(result.notes()).anyMatch(n -> n.contains("calcChain"));
    }

    @Test
    @DisplayName("CA3 — ajouter des lignes au tableau : style de ligne repris, tableau et dimension étendus")
    void appendRowsExtendsTable() {
        XlsxSurgery.Result result = XlsxSurgery.edit(RichWorkbookFixture.build(), List.of(), List.of(
                new XlsxSurgery.RowAppend("Serveurs", null, null, List.of(
                        List.of(J.textNode("srv-03"), J.textNode("Linux")),
                        List.of(J.textNode("srv-04"), J.nullNode())))));
        assertThat(result.changes()).extracting(XlsxSurgery.Change::ref).containsExactly("A4", "B4", "A5");
        String sheet = part(result.bytes(), "xl/worksheets/sheet2.xml");
        assertThat(sheet).contains("<dimension ref=\"A1:B5\"/>")
                .contains("<row r=\"4\" ht=\"18\" customHeight=\"1\"><c r=\"A4\" t=\"inlineStr\">");
        String table = part(result.bytes(), "xl/tables/table1.xml");
        assertThat(table).contains("ref=\"A1:B5\" totalsRowShown").contains("<autoFilter ref=\"A1:B5\"/>");
        assertThat(result.changedParts()).containsExactlyInAnyOrder("xl/worksheets/sheet2.xml",
                "xl/tables/table1.xml", "xl/workbook.xml");
        assertThat(result.notes()).anyMatch(n -> n.contains("A1:B3 → A1:B5"));
    }

    @Test
    @DisplayName("ajout sans tableau : sous la dernière ligne remplie, à partir de la colonne demandée")
    void appendRowsWithoutTable() {
        XlsxSurgery.Result result = XlsxSurgery.edit(RichWorkbookFixture.build(), List.of(), List.of(
                new XlsxSurgery.RowAppend("Groupe", null, "A", List.of(
                        List.of(J.textNode("Edenred Italie"), J.numberNode(42))))));
        assertThat(result.changes()).extracting(XlsxSurgery.Change::ref).containsExactly("A4", "B4");
        // Le format monétaire de la colonne B de la dernière ligne est repris.
        assertThat(part(result.bytes(), "xl/worksheets/sheet1.xml")).contains("<c r=\"B4\" s=\"2\"><v>42</v></c>")
                .contains("<dimension ref=\"A1:C4\"/>");
    }

    @Test
    @DisplayName("lecture : feuilles et tableaux, cellules d'une plage, recherche d'un libellé")
    void reading() {
        byte[] source = RichWorkbookFixture.build();
        assertThat(XlsxSurgery.sheets(source)).extracting(XlsxSurgery.SheetInfo::name)
                .containsExactly("Groupe", "Serveurs", "TCD");
        assertThat(XlsxSurgery.sheets(source).get(1).tables()).containsExactly("TServeurs (A1:B3)");
        assertThat(XlsxSurgery.cells(source, "Groupe", "A2:C2", 50)).extracting(XlsxSurgery.CellValue::display)
                .containsExactly("Edenred France", "1200.5", "=B2*2 [2401]");
        assertThat(XlsxSurgery.find(source, null, "edenred", 10)).extracting(c -> c.sheet() + "!" + c.ref())
                .containsExactly("Groupe!A2", "Groupe!A3");
    }

    @Test
    @DisplayName("refus nommés : feuille, référence, doublon, ligne non vide, chiffré, pas un zip, rien à écrire")
    void refusals() {
        byte[] source = RichWorkbookFixture.build();
        JsonNode one = J.numberNode(1);
        assertThatThrownBy(() -> XlsxSurgery.edit(source, List.of(new XlsxSurgery.CellEdit("Nope", "A1", one)),
                List.of())).hasMessageContaining("Feuilles : Groupe, Serveurs, TCD");
        assertThatThrownBy(() -> XlsxSurgery.edit(source, List.of(new XlsxSurgery.CellEdit(null, "1A", one)),
                List.of())).hasMessageContaining("illisible");
        assertThatThrownBy(() -> XlsxSurgery.edit(source, List.of(new XlsxSurgery.CellEdit(null, "A1", one),
                new XlsxSurgery.CellEdit(null, "$A$1", one)), List.of())).hasMessageContaining("deux fois");
        assertThatThrownBy(() -> XlsxSurgery.edit(source, List.of(), List.of())).hasMessageContaining("Rien");
        assertThatThrownBy(() -> XlsxSurgery.edit(source, List.of(), List.of(new XlsxSurgery.RowAppend("Serveurs",
                "Inconnu", null, List.of(List.of(one)))))).hasMessageContaining("TServeurs");
        assertThatThrownBy(() -> XlsxSurgery.edit(source, List.of(), List.of(new XlsxSurgery.RowAppend("Serveurs",
                null, null, List.of(List.of(one, one, one)))))).hasMessageContaining("2 colonnes");
        byte[] cfb = {(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, 0, 0};
        assertThatThrownBy(() -> XlsxSurgery.sheets(cfb)).hasMessageContaining("chiffré");
        assertThatThrownBy(() -> XlsxSurgery.sheets("hello".getBytes(StandardCharsets.UTF_8)))
                .hasMessageContaining("pas un classeur");
    }

    @Test
    @DisplayName("ligne sous les données déjà remplie : refus, rien n'est écrasé")
    void appendRefusesNonEmptyTarget() {
        Map<String, String> parts = RichWorkbookFixture.parts();
        parts.put("xl/worksheets/sheet1.xml", parts.get("xl/worksheets/sheet1.xml").replace(
                "</sheetData>", "<row r=\"5\"><c r=\"A5\"><v>7</v></c></row></sheetData>"));
        byte[] source = RichWorkbookFixture.zip(parts);
        // La dernière ligne remplie est la 5 : l'ajout va en 6, sans écraser.
        XlsxSurgery.Result ok = XlsxSurgery.edit(source, List.of(), List.of(new XlsxSurgery.RowAppend("Groupe",
                null, "A", List.of(List.of(J.textNode("x"))))));
        assertThat(ok.changes()).extracting(XlsxSurgery.Change::ref).containsExactly("A6");
        // Une formule partagée maître ne s'écrase pas.
        parts.put("xl/worksheets/sheet1.xml", parts.get("xl/worksheets/sheet1.xml").replace(
                "<f>B2*2</f>", "<f t=\"shared\" ref=\"C2:C3\" si=\"0\">B2*2</f>"));
        assertThatThrownBy(() -> XlsxSurgery.edit(RichWorkbookFixture.zip(parts), List.of(
                new XlsxSurgery.CellEdit("Groupe", "C2", J.numberNode(1))), List.of()))
                .hasMessageContaining("formule partagée");
    }

    @Test
    @DisplayName("feuille préfixée (x:) et sheetData vide : la cellule est créée avec le bon préfixe")
    void prefixedAndEmptySheet() {
        Map<String, String> parts = RichWorkbookFixture.parts();
        parts.put("xl/worksheets/sheet3.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <x:worksheet xmlns:x="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><x:sheetData/></x:worksheet>""");
        XlsxSurgery.Result result = XlsxSurgery.edit(RichWorkbookFixture.zip(parts), List.of(
                new XlsxSurgery.CellEdit("TCD", "B2", J.booleanNode(true))), List.of());
        assertThat(part(result.bytes(), "xl/worksheets/sheet3.xml"))
                .contains("<x:sheetData><x:row r=\"2\"><x:c r=\"B2\" t=\"b\"><x:v>1</x:v></x:c></x:row></x:sheetData>");
        assertThat(result.changes().get(0).after()).isEqualTo("VRAI");
    }
}
