package fr.claudegateway.office;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * <b>Lire et modifier un classeur .xlsx EXISTANT, de façon chirurgicale</b> (F-297 / SF-297-01).
 *
 * <p><b>Pourquoi pas un aller-retour par une bibliothèque</b> (Apache POI, openpyxl) : elles relisent tout le
 * classeur dans leur modèle puis le réécrivent — et ce qu'elles ne modélisent pas (étiquette de confidentialité,
 * validations étendues {@code x14}, parties inconnues) se perd ou se réécrit. La mesure de la mini-spec l'a
 * établi. Ici, le paquet ZIP est relu <b>partie par partie</b> ; seules les parties réellement touchées sont
 * réécrites, et dans ces parties, <b>seules les cellules visées</b> (et la dimension) changent : le reste du
 * texte XML est recopié tel quel. Toutes les autres parties ressortent <b>à l'octet près</b>.</p>
 *
 * <p><b>Ce qui change, au plus</b> : la feuille éditée ; {@code workbook.xml} (un attribut
 * {@code fullCalcOnLoad="1"}, pour qu'Excel recalcule les formules qui dépendent des valeurs écrites) ; la partie
 * du tableau Excel étendu par un ajout de lignes ; et, seulement si une cellule à formule est écrasée,
 * {@code calcChain.xml} est retirée (Excel la reconstruit — la laisser pointer une formule disparue déclenche une
 * « réparation »). Les textes écrits le sont en <b>chaînes en ligne</b> ({@code inlineStr}) : la table des
 * chaînes partagées n'est pas touchée.</p>
 *
 * <p>Classe pure : ni réseau, ni disque, ni Spring.</p>
 */
public final class XlsxSurgery {

    /** Bornes : au-delà, un refus dit plutôt qu'un traitement interminable (et pas de bombe ZIP). */
    static final long MAX_UNCOMPRESSED = 300L * 1024 * 1024;
    static final int MAX_ENTRIES = 20_000;
    static final int MAX_CELL_EDITS = 2_000;
    static final int MAX_APPENDED_ROWS = 1_000;
    static final int MAX_TEXT = 32_767;
    static final int MAX_COL = 16_384;
    static final int MAX_ROW = 1_048_576;

    private static final String P = "(?:[A-Za-z_][\\w.-]*:)?";
    private static final Pattern ROW = Pattern.compile("<" + P + "row\\b[^>]*?(?:/>|>.*?</" + P + "row>)",
            Pattern.DOTALL);
    private static final Pattern CELL = Pattern.compile("<" + P + "c\\b[^>]*?(?:/>|>.*?</" + P + "c>)",
            Pattern.DOTALL);
    private static final Pattern OPEN_TAG = Pattern.compile("^<[^>]*>");
    private static final Pattern V = Pattern.compile("<" + P + "v\\b[^>]*>(.*?)</" + P + "v>", Pattern.DOTALL);
    private static final Pattern F = Pattern.compile("<" + P + "f\\b([^>]*?)(?:/>|>(.*?)</" + P + "f>)",
            Pattern.DOTALL);
    private static final Pattern IS = Pattern.compile("<" + P + "is\\b[^>]*>(.*?)</" + P + "is>", Pattern.DOTALL);
    private static final Pattern T = Pattern.compile("<" + P + "t\\b[^>]*?(?:/>|>(.*?)</" + P + "t>)",
            Pattern.DOTALL);
    private static final Pattern RPH = Pattern.compile("<" + P + "rPh\\b.*?</" + P + "rPh>", Pattern.DOTALL);
    private static final Pattern SI = Pattern.compile("<" + P + "si\\b[^>]*?(?:/>|>(.*?)</" + P + "si>)",
            Pattern.DOTALL);
    private static final Pattern SHEET = Pattern.compile("<" + P + "sheet\\b[^>]*>");
    private static final Pattern REL = Pattern.compile("<" + P + "Relationship\\b[^>]*>");
    private static final Pattern REF = Pattern.compile("^\\$?([A-Za-z]{1,3})\\$?(\\d{1,7})$");

    private XlsxSurgery() {
    }

    /** Un refus <b>nommé</b> : le message part tel quel vers l'agent. */
    public static final class Refused extends RuntimeException {

        private static final long serialVersionUID = 1L;

        public Refused(String message) {
            super(message);
        }
    }

    /** Une cellule à écrire : {@code value} JSON — nombre, texte, booléen, {@code null} (vider) ; « =… » = formule. */
    public record CellEdit(String sheet, String ref, JsonNode value) {
    }

    /** Des lignes à ajouter en bas d'un tableau Excel nommé, du seul tableau de la feuille, ou des données. */
    public record RowAppend(String sheet, String table, String startColumn, List<List<JsonNode>> rows) {
    }

    /** Une ligne du diff cellule par cellule. */
    public record Change(String sheet, String ref, String before, String after) {
    }

    /** Le classeur modifié, le diff, et la preuve de fidélité (parties inchangées à l'octet). */
    public record Result(byte[] bytes, List<Change> changes, List<String> changedParts, int unchangedParts,
            int totalParts, List<String> notes) {
    }

    // ------------------------------------------------------------------------------------------------------------
    // Lecture
    // ------------------------------------------------------------------------------------------------------------

    /** Le sommaire d'une feuille. */
    public record SheetInfo(String name, String dimension, List<String> tables) {
    }

    /** Une cellule lue : référence et valeur affichable. */
    public record CellValue(String ref, int row, int col, String display) {
    }

    /** Les feuilles du classeur, dans l'ordre. */
    public static List<SheetInfo> sheets(byte[] xlsx) {
        Book book = Book.open(xlsx);
        List<SheetInfo> out = new ArrayList<>();
        for (SheetRef ref : book.sheetRefs) {
            Sheet sheet = book.sheet(ref.name);
            List<String> tables = new ArrayList<>();
            for (Table t : book.tables(sheet)) {
                tables.add(t.name + " (" + t.ref + ")");
            }
            out.add(new SheetInfo(ref.name, sheet.dimension(), tables));
        }
        return out;
    }

    /**
     * Les cellules non vides d'une feuille, dans une plage facultative ({@code A1:H40}), bornées à {@code max}.
     */
    public static List<CellValue> cells(byte[] xlsx, String sheetName, String range, int max) {
        Book book = Book.open(xlsx);
        Sheet sheet = book.sheet(sheetName);
        int[] box = range == null || range.isBlank() ? null : parseRange(range);
        List<CellValue> out = new ArrayList<>();
        for (Row row : sheet.rows()) {
            if (box != null && (row.r < box[1] || row.r > box[3])) {
                continue;
            }
            for (Cell cell : row.cells()) {
                if (box != null && (cell.col < box[0] || cell.col > box[2])) {
                    continue;
                }
                String display = book.display(cell);
                if (!display.isEmpty()) {
                    out.add(new CellValue(colName(cell.col) + cell.row, cell.row, cell.col, display));
                    if (out.size() >= max) {
                        return out;
                    }
                }
            }
        }
        return out;
    }

    /** Les cellules dont la valeur contient {@code needle} (casse ignorée), toutes feuilles ou une seule. */
    public static List<Change> find(byte[] xlsx, String sheetName, String needle, int max) {
        Book book = Book.open(xlsx);
        String lower = needle.toLowerCase(Locale.ROOT);
        List<Change> out = new ArrayList<>();
        for (SheetRef ref : book.sheetRefs) {
            if (sheetName != null && !sheetName.isBlank() && !ref.name.equalsIgnoreCase(sheetName.strip())) {
                continue;
            }
            Sheet sheet = book.sheet(ref.name);
            for (Row row : sheet.rows()) {
                for (Cell cell : row.cells()) {
                    String display = book.display(cell);
                    if (display.toLowerCase(Locale.ROOT).contains(lower)) {
                        out.add(new Change(ref.name, colName(cell.col) + cell.row, display, null));
                        if (out.size() >= max) {
                            return out;
                        }
                    }
                }
            }
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------------------------
    // Écriture
    // ------------------------------------------------------------------------------------------------------------

    /** Applique les écritures puis les ajouts, vérifie le résultat relu, et rend le classeur avec son diff. */
    public static Result edit(byte[] xlsx, List<CellEdit> edits, List<RowAppend> appends) {
        List<CellEdit> cellEdits = edits == null ? List.of() : edits;
        List<RowAppend> rowAppends = appends == null ? List.of() : appends;
        if (cellEdits.isEmpty() && rowAppends.isEmpty()) {
            throw new Refused("Rien à écrire : donne « set_cells » et/ou « append_rows ».");
        }
        if (cellEdits.size() > MAX_CELL_EDITS) {
            throw new Refused("Trop de cellules (" + cellEdits.size() + ", maximum " + MAX_CELL_EDITS + ").");
        }
        Book book = Book.open(xlsx);
        List<Change> changes = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        boolean[] formulaOverwritten = {false};

        for (CellEdit edit : cellEdits) {
            Sheet sheet = book.sheet(edit.sheet());
            int[] rc = parseRef(edit.ref());
            String key = sheet.name + "!" + colName(rc[0]) + rc[1];
            if (!seen.add(key)) {
                throw new Refused("La cellule " + key + " est écrite deux fois dans la même demande.");
            }
            changes.add(write(book, sheet, rc[1], rc[0], edit.value(), null, formulaOverwritten));
        }

        for (RowAppend append : rowAppends) {
            changes.addAll(append(book, append, notes, formulaOverwritten));
        }

        if (formulaOverwritten[0]) {
            book.dropCalcChain();
            notes.add("Une cellule à formule a été écrasée : la chaîne de calcul (calcChain.xml) est retirée, "
                    + "Excel la reconstruit à l'ouverture.");
        }
        book.forceRecalcOnLoad();
        for (Sheet sheet : book.loadedSheets.values()) {
            if (sheet.dirty) {
                book.parts.put(sheet.path, sheet.serialize().getBytes(StandardCharsets.UTF_8));
                if (sheet.isProtected()) {
                    notes.add("La feuille « " + sheet.name + " » est protégée : les cellules ont été écrites "
                            + "quand même (la protection n'empêche que la saisie dans Excel).");
                }
            }
        }
        byte[] out = book.zip();
        return verify(xlsx, out, changes, notes);
    }

    /** Relit le classeur produit : chaque valeur écrite doit y être, et chaque autre partie inchangée à l'octet. */
    private static Result verify(byte[] before, byte[] after, List<Change> changes, List<String> notes) {
        Map<String, byte[]> a = unzip(before);
        Map<String, byte[]> b = unzip(after);
        List<String> changed = new ArrayList<>();
        int same = 0;
        for (Map.Entry<String, byte[]> e : a.entrySet()) {
            byte[] other = b.get(e.getKey());
            if (other == null) {
                changed.add(e.getKey() + " (retirée)");
            } else if (Arrays.equals(e.getValue(), other)) {
                same++;
            } else {
                changed.add(e.getKey());
            }
        }
        for (String name : b.keySet()) {
            if (!a.containsKey(name)) {
                changed.add(name + " (ajoutée)");
            }
        }
        Book reread = Book.open(after);
        for (Change change : changes) {
            Sheet sheet = reread.sheet(change.sheet());
            int[] rc = parseRef(change.ref());
            Cell cell = sheet.findCell(rc[1], rc[0]);
            String got = cell == null ? "" : reread.display(cell);
            if (!got.equals(change.after())) {
                throw new Refused("Vérification en échec sur " + change.sheet() + "!" + change.ref() + " : attendu « "
                        + change.after() + " », relu « " + got + " ». Aucun fichier n'est écrit.");
            }
        }
        return new Result(after, changes, changed, same, a.size(), notes);
    }

    private static Change write(Book book, Sheet sheet, int rowIndex, int colIndex, JsonNode value, String style,
            boolean[] formulaOverwritten) {
        Row row = sheet.row(rowIndex, true);
        Cell cell = row.cell(colIndex, true);
        String before = book.display(cell);
        String oldTag = cell.openTag();
        Matcher f = F.matcher(cell.raw);
        if (f.find()) {
            String fAttrs = f.group(1);
            String type = attr(fAttrs, "t");
            String fref = attr(fAttrs, "ref");
            if (fref != null && fref.contains(":") && ("shared".equals(type) || "array".equals(type))) {
                throw new Refused("La cellule " + sheet.name + "!" + colName(colIndex) + rowIndex + " porte une "
                        + ("array".equals(type) ? "formule matricielle" : "formule partagée") + " qui couvre " + fref
                        + " : l'écraser casserait les autres cellules. Écris une autre cellule, ou modifie le "
                        + "classeur dans Excel.");
            }
            formulaOverwritten[0] = true;
        }
        String s = style != null ? style : attr(oldTag, "s");
        cell.raw = buildCell(sheet.prefix, colName(colIndex) + rowIndex, s, value);
        cell.dirty = true;
        row.dirty = true;
        sheet.dirty = true;
        sheet.touch(rowIndex, colIndex);
        return new Change(sheet.name, colName(colIndex) + rowIndex, before, book.display(cell));
    }

    private static List<Change> append(Book book, RowAppend append, List<String> notes,
            boolean[] formulaOverwritten) {
        List<List<JsonNode>> rows = append.rows() == null ? List.of() : append.rows();
        if (rows.isEmpty()) {
            throw new Refused("append_rows.rows est vide : donne au moins une ligne.");
        }
        if (rows.size() > MAX_APPENDED_ROWS) {
            throw new Refused("Trop de lignes à ajouter (" + rows.size() + ", maximum " + MAX_APPENDED_ROWS + ").");
        }
        Sheet sheet = book.sheet(append.sheet());
        List<Table> tables = book.tables(sheet);
        Table table = null;
        if (append.table() != null && !append.table().isBlank()) {
            String wanted = append.table().strip();
            for (Table t : tables) {
                if (t.name.equalsIgnoreCase(wanted)) {
                    table = t;
                }
            }
            if (table == null) {
                throw new Refused("Tableau « " + wanted + " » introuvable sur la feuille « " + sheet.name
                        + " ». Tableaux présents : " + (tables.isEmpty() ? "aucun" : names(tables)) + ".");
            }
        } else if (tables.size() == 1 && (append.startColumn() == null || append.startColumn().isBlank())) {
            table = tables.get(0);
        } else if (tables.size() > 1 && (append.startColumn() == null || append.startColumn().isBlank())) {
            throw new Refused("La feuille « " + sheet.name + " » porte plusieurs tableaux (" + names(tables)
                    + ") : nomme celui à compléter dans « table ».");
        }

        int firstCol;
        int lastRow;
        int width;
        if (table != null) {
            if (table.totalsRows > 0) {
                throw new Refused("Le tableau « " + table.name + " » a une ligne de totaux : un ajout en bas "
                        + "passerait sous le total. Écris les cellules visées avec set_cells, ou retire la ligne "
                        + "de totaux dans Excel.");
            }
            int[] box = parseRange(table.ref);
            firstCol = box[0];
            lastRow = box[3];
            width = box[2] - box[0] + 1;
        } else {
            firstCol = append.startColumn() == null || append.startColumn().isBlank() ? 1
                    : colIndex(append.startColumn().strip().replace("$", ""));
            lastRow = sheet.lastUsedRow(book);
            width = MAX_COL - firstCol + 1;
        }
        for (List<JsonNode> values : rows) {
            if (values.size() > width) {
                throw new Refused("Une ligne ajoutée a " + values.size() + " valeurs, le tableau « "
                        + (table == null ? "" : table.name) + " » n'a que " + width + " colonnes.");
            }
        }
        Row template = sheet.row(lastRow, false);
        List<Change> changes = new ArrayList<>();
        int r = lastRow;
        for (List<JsonNode> values : rows) {
            r++;
            if (r > MAX_ROW) {
                throw new Refused("La feuille est pleine : plus de ligne après " + MAX_ROW + ".");
            }
            for (int i = 0; i < values.size(); i++) {
                Cell existing = sheet.findCell(r, firstCol + i);
                if (existing != null && !book.display(existing).isEmpty()) {
                    throw new Refused("La ligne " + r + " sous " + (table == null ? "les données" : "le tableau « "
                            + table.name + " »") + " n'est pas vide (" + colName(firstCol + i) + r + " = « "
                            + book.display(existing) + " ») : l'ajout l'écraserait. Rien n'est écrit.");
                }
            }
            if (sheet.row(r, false) == null && template != null) {
                sheet.row(r, true).inheritFrom(template);
            }
            for (int i = 0; i < values.size(); i++) {
                JsonNode value = values.get(i);
                if (value == null || value.isNull() || value.isMissingNode()) {
                    continue;
                }
                Cell model = template == null ? null : template.findCell(firstCol + i);
                String style = model == null ? null : attr(model.openTag(), "s");
                changes.add(write(book, sheet, r, firstCol + i, value, style, formulaOverwritten));
            }
        }
        if (table != null) {
            int[] box = parseRange(table.ref);
            String newRef = colName(box[0]) + box[1] + ":" + colName(box[2]) + r;
            book.extendTable(table, newRef);
            if (table.hasCalculatedColumn) {
                notes.add("Le tableau « " + table.name + " » a des colonnes calculées : leurs formules ne sont pas "
                        + "recopiées dans les lignes ajoutées — donne leur valeur, ou « =… » la formule.");
            }
            notes.add("Tableau « " + table.name + " » étendu : " + table.ref + " → " + newRef + ".");
        }
        return changes;
    }

    private static String names(List<Table> tables) {
        List<String> n = new ArrayList<>();
        for (Table t : tables) {
            n.add(t.name);
        }
        return String.join(", ", n);
    }

    static String buildCell(String prefix, String ref, String style, JsonNode value) {
        StringBuilder sb = new StringBuilder("<").append(prefix).append("c r=\"").append(ref).append('"');
        if (style != null) {
            sb.append(" s=\"").append(escape(style)).append('"');
        }
        if (value == null || value.isNull() || value.isMissingNode()
                || (value.isTextual() && value.asText().isEmpty())) {
            return sb.append("/>").toString();
        }
        if (value.isBoolean()) {
            return sb.append(" t=\"b\"><").append(prefix).append("v>").append(value.asBoolean() ? "1" : "0")
                    .append("</").append(prefix).append("v></").append(prefix).append("c>").toString();
        }
        if (value.isNumber()) {
            return sb.append("><").append(prefix).append("v>").append(number(value)).append("</").append(prefix)
                    .append("v></").append(prefix).append("c>").toString();
        }
        if (!value.isTextual()) {
            throw new Refused("Valeur non prise en charge pour " + ref + " : nombre, texte, booléen ou null.");
        }
        String text = value.asText();
        if (text.length() > MAX_TEXT) {
            throw new Refused("Texte trop long pour " + ref + " (" + text.length() + " caractères, Excel en "
                    + "accepte " + MAX_TEXT + ").");
        }
        if (text.length() > 1 && text.charAt(0) == '=') {
            return sb.append("><").append(prefix).append("f>").append(escape(text.substring(1))).append("</")
                    .append(prefix).append("f></").append(prefix).append("c>").toString();
        }
        return sb.append(" t=\"inlineStr\"><").append(prefix).append("is><").append(prefix)
                .append("t xml:space=\"preserve\">").append(escape(text)).append("</").append(prefix).append("t></")
                .append(prefix).append("is></").append(prefix).append("c>").toString();
    }

    private static String number(JsonNode value) {
        if (value.isIntegralNumber()) {
            return value.bigIntegerValue().toString();
        }
        double d = value.asDouble();
        if (!Double.isFinite(d)) {
            throw new Refused("Nombre non fini refusé.");
        }
        BigDecimal bd = value.decimalValue().stripTrailingZeros();
        return bd.scale() < -15 || bd.scale() > 20 ? bd.toString() : bd.toPlainString();
    }

    // ------------------------------------------------------------------------------------------------------------
    // Le classeur
    // ------------------------------------------------------------------------------------------------------------

    private record SheetRef(String name, String path) {
    }

    private static final class Table {
        String name;
        String ref;
        String path;
        int totalsRows;
        boolean hasCalculatedColumn;
    }

    private static final class Book {
        final LinkedHashMap<String, byte[]> parts;
        final String workbookPath;
        final List<SheetRef> sheetRefs = new ArrayList<>();
        final Map<String, Sheet> loadedSheets = new LinkedHashMap<>();
        List<String> sharedStrings;
        String sharedStringsPath;

        private Book(LinkedHashMap<String, byte[]> parts) {
            this.parts = parts;
            String rootRels = text("_rels/.rels");
            String wb = null;
            if (rootRels != null) {
                for (String rel : all(REL, rootRels)) {
                    String type = attr(rel, "Type");
                    if (type != null && type.endsWith("/officeDocument")) {
                        wb = resolve("", attr(rel, "Target"));
                    }
                }
            }
            if (wb == null || !parts.containsKey(wb)) {
                wb = parts.containsKey("xl/workbook.xml") ? "xl/workbook.xml" : null;
            }
            if (wb == null) {
                if (parts.containsKey("xl/workbook.bin")) {
                    throw new Refused("Classeur binaire (.xlsb) non pris en charge : enregistre-le en .xlsx.");
                }
                throw new Refused("Ce fichier n'est pas un classeur Excel (.xlsx) : pas de workbook.xml.");
            }
            this.workbookPath = wb;
            Map<String, String> rels = rels(wb);
            for (String sheet : all(SHEET, text(wb))) {
                String name = unescape(attr(sheet, "name"));
                String rid = attrSuffix(sheet, ":id");
                String target = rid == null ? null : rels.get(rid);
                if (name != null && target != null) {
                    sheetRefs.add(new SheetRef(name, target));
                }
            }
            for (String rel : relTags(wb)) {
                String type = attr(rel, "Type");
                if (type != null && type.endsWith("/sharedStrings")) {
                    sharedStringsPath = resolve(dir(wb), attr(rel, "Target"));
                }
            }
        }

        static Book open(byte[] xlsx) {
            return new Book(unzip(xlsx));
        }

        String text(String part) {
            byte[] b = parts.get(part);
            return b == null ? null : new String(b, StandardCharsets.UTF_8);
        }

        List<String> relTags(String part) {
            String rels = text(dir(part) + "_rels/" + part.substring(part.lastIndexOf('/') + 1) + ".rels");
            return rels == null ? List.of() : all(REL, rels);
        }

        /** Id → chemin résolu, pour les relations internes d'une partie. */
        Map<String, String> rels(String part) {
            Map<String, String> out = new LinkedHashMap<>();
            for (String rel : relTags(part)) {
                if (!"External".equals(attr(rel, "TargetMode"))) {
                    out.put(attr(rel, "Id"), resolve(dir(part), attr(rel, "Target")));
                }
            }
            return out;
        }

        Sheet sheet(String name) {
            if (sheetRefs.isEmpty()) {
                throw new Refused("Le classeur ne déclare aucune feuille.");
            }
            SheetRef ref = null;
            if (name == null || name.isBlank()) {
                ref = sheetRefs.get(0);
            } else {
                for (SheetRef r : sheetRefs) {
                    if (r.name.equalsIgnoreCase(name.strip())) {
                        ref = r;
                    }
                }
            }
            if (ref == null) {
                List<String> names = new ArrayList<>();
                sheetRefs.forEach(r -> names.add(r.name));
                throw new Refused("Feuille « " + name + " » introuvable. Feuilles : " + String.join(", ", names) + ".");
            }
            SheetRef found = ref;
            return loadedSheets.computeIfAbsent(found.path, p -> {
                String xml = text(p);
                if (xml == null) {
                    throw new Refused("La feuille « " + found.name + " » n'est pas une feuille de calcul (graphique ?).");
                }
                return new Sheet(found.name, p, xml);
            });
        }

        List<Table> tables(Sheet sheet) {
            List<Table> out = new ArrayList<>();
            for (String rel : relTags(sheet.path)) {
                String type = attr(rel, "Type");
                if (type == null || !type.endsWith("/table")) {
                    continue;
                }
                String path = resolve(dir(sheet.path), attr(rel, "Target"));
                String xml = text(path);
                if (xml == null) {
                    continue;
                }
                Matcher root = Pattern.compile("<" + P + "table\\b[^>]*>").matcher(xml);
                if (!root.find()) {
                    continue;
                }
                Table t = new Table();
                t.path = path;
                String display = attr(root.group(), "displayName");
                t.name = unescape(display != null ? display : attr(root.group(), "name"));
                t.ref = attr(root.group(), "ref");
                String totals = attr(root.group(), "totalsRowCount");
                t.totalsRows = totals == null ? 0 : Integer.parseInt(totals);
                t.hasCalculatedColumn = xml.contains("calculatedColumnFormula");
                if (t.name != null && t.ref != null) {
                    out.add(t);
                }
            }
            return out;
        }

        void extendTable(Table table, String newRef) {
            String xml = text(table.path);
            String oldRef = "ref=\"" + table.ref + "\"";
            Matcher root = Pattern.compile("<" + P + "table\\b[^>]*>").matcher(xml);
            root.find();
            String tag = root.group().replace(oldRef, "ref=\"" + newRef + "\"");
            String rest = xml.substring(root.end());
            Matcher af = Pattern.compile("<" + P + "autoFilter\\b[^>]*>").matcher(rest);
            if (af.find()) {
                rest = rest.substring(0, af.start()) + af.group().replace(oldRef, "ref=\"" + newRef + "\"")
                        + rest.substring(af.end());
            }
            parts.put(table.path, (xml.substring(0, root.start()) + tag + rest).getBytes(StandardCharsets.UTF_8));
        }

        List<String> sharedStrings() {
            if (sharedStrings == null) {
                sharedStrings = new ArrayList<>();
                String xml = sharedStringsPath == null ? null : text(sharedStringsPath);
                if (xml != null) {
                    Matcher m = SI.matcher(xml);
                    while (m.find()) {
                        sharedStrings.add(m.group(1) == null ? "" : texts(m.group(1)));
                    }
                }
            }
            return sharedStrings;
        }

        /** La valeur lisible d'une cellule : texte, nombre, VRAI/FAUX, erreur ; formule « =… [valeur] ». */
        String display(Cell cell) {
            String raw = cell.raw;
            String tag = cell.openTag();
            if (tag.endsWith("/>")) {
                return "";
            }
            String type = attr(tag, "t");
            Matcher vm = V.matcher(raw);
            String v = vm.find() ? unescape(vm.group(1)) : null;
            String value;
            if ("inlineStr".equals(type)) {
                Matcher is = IS.matcher(raw);
                value = is.find() ? texts(is.group(1)) : "";
            } else if ("s".equals(type)) {
                List<String> sst = sharedStrings();
                int i = v == null ? -1 : parseInt(v.strip());
                value = i >= 0 && i < sst.size() ? sst.get(i) : "";
            } else if ("b".equals(type)) {
                value = v == null ? "" : "1".equals(v.strip()) ? "VRAI" : "FAUX";
            } else {
                value = v == null ? "" : v;
            }
            Matcher f = F.matcher(raw);
            if (f.find()) {
                String formula = f.group(2) == null || f.group(2).isEmpty() ? "(formule partagée)"
                        : unescape(f.group(2));
                return "=" + formula + (value.isEmpty() ? "" : " [" + value + "]");
            }
            return value;
        }

        void dropCalcChain() {
            String rels = dir(workbookPath) + "_rels/" + workbookPath.substring(workbookPath.lastIndexOf('/') + 1)
                    + ".rels";
            String relXml = text(rels);
            if (relXml == null) {
                return;
            }
            String chain = null;
            for (String rel : all(REL, relXml)) {
                String type = attr(rel, "Type");
                if (type != null && type.endsWith("/calcChain")) {
                    chain = resolve(dir(workbookPath), attr(rel, "Target"));
                    relXml = relXml.replace(rel, "");
                }
            }
            if (chain == null) {
                return;
            }
            parts.put(rels, relXml.getBytes(StandardCharsets.UTF_8));
            parts.remove(chain);
            String ct = text("[Content_Types].xml");
            if (ct != null) {
                Matcher m = Pattern.compile("<" + P + "Override\\b[^>]*PartName=\"/" + Pattern.quote(chain)
                        + "\"[^>]*>").matcher(ct);
                if (m.find()) {
                    parts.put("[Content_Types].xml",
                            (ct.substring(0, m.start()) + ct.substring(m.end())).getBytes(StandardCharsets.UTF_8));
                }
            }
        }

        /** {@code fullCalcOnLoad="1"} : Excel recalcule les formules qui dépendent des valeurs écrites. */
        void forceRecalcOnLoad() {
            String xml = text(workbookPath);
            Matcher calc = Pattern.compile("<(" + P + ")calcPr\\b[^>]*?/?>").matcher(xml);
            String updated;
            if (calc.find()) {
                String tag = calc.group();
                if ("1".equals(attr(tag, "fullCalcOnLoad")) || "true".equals(attr(tag, "fullCalcOnLoad"))) {
                    return;
                }
                updated = xml.substring(0, calc.start()) + setAttr(tag, "fullCalcOnLoad", "1")
                        + xml.substring(calc.end());
            } else {
                Matcher root = Pattern.compile("<(" + P + ")workbook\\b").matcher(xml);
                String prefix = root.find() ? root.group(1) : "";
                Matcher after = Pattern.compile("<" + P + "(?:oleSize|customWorkbookViews|pivotCaches|smartTagPr|"
                        + "smartTagTypes|webPublishing|fileRecoveryPr|webPublishObjects|extLst)\\b|</" + P
                        + "workbook>").matcher(xml);
                if (!after.find()) {
                    return;
                }
                updated = xml.substring(0, after.start()) + "<" + prefix + "calcPr fullCalcOnLoad=\"1\"/>"
                        + xml.substring(after.start());
            }
            parts.put(workbookPath, updated.getBytes(StandardCharsets.UTF_8));
        }

        byte[] zip() {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
                for (Map.Entry<String, byte[]> e : parts.entrySet()) {
                    zip.putNextEntry(new ZipEntry(e.getKey()));
                    zip.write(e.getValue());
                    zip.closeEntry();
                }
            } catch (IOException e) {
                throw new Refused("Écriture du classeur impossible.");
            }
            return bytes.toByteArray();
        }
    }

    // ------------------------------------------------------------------------------------------------------------
    // La feuille : sheetData découpée en lignes et en cellules, le reste recopié tel quel
    // ------------------------------------------------------------------------------------------------------------

    private static final class Sheet {
        final String name;
        final String path;
        final String xml;
        final String prefix;
        /** Le texte avant le contenu de sheetData (balise ouvrante comprise), et après (balise fermante comprise). */
        final String head;
        final String tail;
        /** Les morceaux du contenu : {@link String} (blancs, autres balises) ou {@link Row}. */
        final List<Object> items = new ArrayList<>();
        boolean dirty;
        int minRow = Integer.MAX_VALUE;
        int maxRow;
        int minCol = Integer.MAX_VALUE;
        int maxCol;

        Sheet(String name, String path, String xml) {
            this.name = name;
            this.path = path;
            this.xml = xml;
            Matcher open = Pattern.compile("<(" + P + ")sheetData\\b[^>]*?(/?)>").matcher(xml);
            if (!open.find()) {
                throw new Refused("La feuille « " + name + " » n'a pas de données lisibles (sheetData absent).");
            }
            this.prefix = open.group(1);
            if (!open.group(2).isEmpty()) {
                String tag = open.group();
                this.head = xml.substring(0, open.start()) + tag.substring(0, tag.length() - 2) + ">";
                this.tail = "</" + prefix + "sheetData>" + xml.substring(open.end());
                return;
            }
            int close = xml.indexOf("</" + prefix + "sheetData>", open.end());
            if (close < 0) {
                throw new Refused("La feuille « " + name + " » est mal formée (sheetData non fermé).");
            }
            this.head = xml.substring(0, open.end());
            this.tail = xml.substring(close);
            String body = xml.substring(open.end(), close);
            Matcher m = ROW.matcher(body);
            int last = 0;
            int previous = 0;
            while (m.find()) {
                if (m.start() > last) {
                    items.add(body.substring(last, m.start()));
                }
                Row row = new Row(m.group(), previous + 1, prefix);
                previous = row.r;
                items.add(row);
                last = m.end();
            }
            if (last < body.length()) {
                items.add(body.substring(last));
            }
        }

        boolean isProtected() {
            Matcher m = Pattern.compile("<" + P + "sheetProtection\\b[^>]*>").matcher(xml);
            return m.find() && ("1".equals(attr(m.group(), "sheet")) || "true".equals(attr(m.group(), "sheet")));
        }

        String dimension() {
            Matcher m = Pattern.compile("<" + P + "dimension\\b[^>]*>").matcher(xml);
            return m.find() ? attr(m.group(), "ref") : null;
        }

        List<Row> rows() {
            List<Row> out = new ArrayList<>();
            for (Object o : items) {
                if (o instanceof Row r) {
                    out.add(r);
                }
            }
            return out;
        }

        Row row(int r, boolean create) {
            int insertAt = items.size();
            for (int i = 0; i < items.size(); i++) {
                if (items.get(i) instanceof Row row) {
                    if (row.r == r) {
                        return row;
                    }
                    if (row.r > r) {
                        insertAt = i;
                        break;
                    }
                }
            }
            if (!create) {
                return null;
            }
            // Après un blanc de fin (retour à la ligne avant </sheetData>), on insère AVANT ce blanc.
            if (insertAt == items.size() && insertAt > 0 && items.get(insertAt - 1) instanceof String s
                    && s.isBlank()) {
                insertAt--;
            }
            Row row = Row.fresh(r, prefix);
            items.add(insertAt, row);
            dirty = true;
            return row;
        }

        Cell findCell(int r, int c) {
            Row row = row(r, false);
            return row == null ? null : row.findCell(c);
        }

        int lastUsedRow(Book book) {
            int last = 0;
            for (Row row : rows()) {
                for (Cell cell : row.cells()) {
                    if (!book.display(cell).isEmpty()) {
                        last = Math.max(last, row.r);
                    }
                }
            }
            return last;
        }

        void touch(int r, int c) {
            minRow = Math.min(minRow, r);
            maxRow = Math.max(maxRow, r);
            minCol = Math.min(minCol, c);
            maxCol = Math.max(maxCol, c);
        }

        String serialize() {
            StringBuilder body = new StringBuilder();
            for (Object o : items) {
                body.append(o instanceof Row r ? r.serialize() : (String) o);
            }
            String head2 = head;
            Matcher dim = Pattern.compile("<" + P + "dimension\\b[^>]*>").matcher(head2);
            if (dim.find() && maxRow > 0) {
                String ref = attr(dim.group(), "ref");
                int[] box = ref == null ? null : tryRange(ref);
                if (box != null) {
                    String merged = colName(Math.min(box[0], minCol)) + Math.min(box[1], minRow) + ":"
                            + colName(Math.max(box[2], maxCol)) + Math.max(box[3], maxRow);
                    head2 = head2.substring(0, dim.start()) + setAttr(dim.group(), "ref", merged)
                            + head2.substring(dim.end());
                }
            }
            return head2 + body + tail;
        }
    }

    private static final class Row {
        int r;
        final String raw;
        final String prefix;
        String open;
        final List<Object> parts = new ArrayList<>();
        boolean dirty;

        private Row(int r, String prefix) {
            this.r = r;
            this.raw = null;
            this.prefix = prefix;
            this.open = "<" + prefix + "row r=\"" + r + "\">";
        }

        Row(String raw, int implicit, String prefix) {
            this.raw = raw;
            this.prefix = prefix;
            Matcher m = OPEN_TAG.matcher(raw);
            m.find();
            String tag = m.group();
            String rAttr = attr(tag, "r");
            this.r = rAttr == null ? implicit : parseInt(rAttr);
            if (tag.endsWith("/>")) {
                this.open = tag.substring(0, tag.length() - 2).stripTrailing() + ">";
                return;
            }
            this.open = tag;
            int closeAt = raw.lastIndexOf("</");
            String body = raw.substring(tag.length(), closeAt);
            Matcher c = CELL.matcher(body);
            int last = 0;
            int previous = 0;
            while (c.find()) {
                if (c.start() > last) {
                    parts.add(body.substring(last, c.start()));
                }
                Cell cell = new Cell(c.group(), r, previous + 1);
                previous = cell.col;
                parts.add(cell);
                last = c.end();
            }
            if (last < body.length()) {
                parts.add(body.substring(last));
            }
        }

        static Row fresh(int r, String prefix) {
            Row row = new Row(r, prefix);
            row.dirty = true;
            return row;
        }

        /** Hauteur et style de ligne du modèle (la dernière ligne du tableau) : la ligne ajoutée lui ressemble. */
        void inheritFrom(Row template) {
            String tag = template.open;
            for (String a : List.of("s", "customFormat", "ht", "customHeight")) {
                String v = attr(tag, a);
                if (v != null) {
                    open = setAttr(open, a, v);
                }
            }
        }

        List<Cell> cells() {
            List<Cell> out = new ArrayList<>();
            for (Object o : parts) {
                if (o instanceof Cell c) {
                    out.add(c);
                }
            }
            return out;
        }

        Cell findCell(int col) {
            for (Object o : parts) {
                if (o instanceof Cell c && c.col == col) {
                    return c;
                }
            }
            return null;
        }

        Cell cell(int col, boolean create) {
            int insertAt = parts.size();
            for (int i = 0; i < parts.size(); i++) {
                if (parts.get(i) instanceof Cell c) {
                    if (c.col == col) {
                        return c;
                    }
                    if (c.col > col) {
                        insertAt = i;
                        break;
                    }
                }
            }
            if (!create) {
                return null;
            }
            // Une extLst de ligne (rare) reste après les cellules.
            if (insertAt == parts.size()) {
                for (int i = 0; i < parts.size(); i++) {
                    if (parts.get(i) instanceof String s && s.contains("extLst")) {
                        insertAt = i;
                        break;
                    }
                }
            }
            Cell cell = new Cell("<" + prefix + "c r=\"" + colName(col) + r + "\"/>", r, col);
            parts.add(insertAt, cell);
            dirty = true;
            String spans = attr(open, "spans");
            if (spans != null && spans.matches("\\d+:\\d+")) {
                String[] lo = spans.split(":");
                int a = Math.min(Integer.parseInt(lo[0]), col);
                int b = Math.max(Integer.parseInt(lo[1]), col);
                open = setAttr(open, "spans", a + ":" + b);
            }
            return cell;
        }

        String serialize() {
            if (!dirty && raw != null) {
                return raw;
            }
            StringBuilder sb = new StringBuilder(open);
            for (Object o : parts) {
                sb.append(o instanceof Cell c ? c.raw : (String) o);
            }
            return sb.append("</").append(prefix).append("row>").toString();
        }
    }

    private static final class Cell {
        String raw;
        final int row;
        final int col;
        boolean dirty;

        Cell(String raw, int row, int implicitCol) {
            this.raw = raw;
            this.row = row;
            String ref = attr(openTagOf(raw), "r");
            int[] rc = ref == null ? null : tryRef(ref);
            this.col = rc == null ? implicitCol : rc[0];
        }

        String openTag() {
            return openTagOf(raw);
        }
    }

    // ------------------------------------------------------------------------------------------------------------
    // Outils
    // ------------------------------------------------------------------------------------------------------------

    static LinkedHashMap<String, byte[]> unzip(byte[] bytes) {
        if (bytes == null || bytes.length < 4) {
            throw new Refused("Fichier vide ou illisible.");
        }
        if ((bytes[0] & 0xFF) == 0xD0 && (bytes[1] & 0xFF) == 0xCF) {
            throw new Refused("Ce classeur est chiffré (mot de passe, ou étiquette de confidentialité avec "
                    + "chiffrement) : il ne se lit qu'avec Excel. Demande une version non chiffrée, ou fais la "
                    + "modification dans Excel.");
        }
        if (bytes[0] != 'P' || bytes[1] != 'K') {
            throw new Refused("Ce fichier n'est pas un classeur .xlsx (pas une archive ZIP).");
        }
        LinkedHashMap<String, byte[]> out = new LinkedHashMap<>();
        long total = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            byte[] buffer = new byte[64 * 1024];
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                if (out.size() >= MAX_ENTRIES) {
                    throw new Refused("Classeur démesuré (plus de " + MAX_ENTRIES + " parties).");
                }
                ByteArrayOutputStream part = new ByteArrayOutputStream();
                int n;
                while ((n = zip.read(buffer)) > 0) {
                    total += n;
                    if (total > MAX_UNCOMPRESSED) {
                        throw new Refused("Classeur démesuré (plus de 300 Mo décompressé).");
                    }
                    part.write(buffer, 0, n);
                }
                out.put(entry.getName(), part.toByteArray());
            }
        } catch (IOException e) {
            throw new Refused("Archive du classeur illisible (" + e.getMessage() + ").");
        }
        if (out.isEmpty()) {
            throw new Refused("Archive du classeur vide.");
        }
        return out;
    }

    private static String openTagOf(String raw) {
        Matcher m = OPEN_TAG.matcher(raw);
        return m.find() ? m.group() : raw;
    }

    private static List<String> all(Pattern p, String text) {
        List<String> out = new ArrayList<>();
        if (text == null) {
            return out;
        }
        Matcher m = p.matcher(text);
        while (m.find()) {
            out.add(m.group());
        }
        return out;
    }

    /** Le texte de tous les {@code <t>} d'un {@code <si>} / {@code <is>} — riches compris, phonétique exclue. */
    private static String texts(String inner) {
        StringBuilder sb = new StringBuilder();
        Matcher t = T.matcher(RPH.matcher(inner).replaceAll(""));
        while (t.find()) {
            if (t.group(1) != null) {
                sb.append(unescape(t.group(1)));
            }
        }
        return sb.toString();
    }

    static String attr(String tag, String name) {
        Matcher m = Pattern.compile("\\s" + Pattern.quote(name) + "\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')").matcher(tag);
        return m.find() ? (m.group(1) != null ? m.group(1) : m.group(2)) : null;
    }

    /** Un attribut préfixé quel que soit son préfixe ({@code r:id}, {@code ns2:id}). */
    private static String attrSuffix(String tag, String suffix) {
        Matcher m = Pattern.compile("\\s[A-Za-z_][\\w.-]*" + Pattern.quote(suffix) + "\\s*=\\s*\"([^\"]*)\"")
                .matcher(tag);
        return m.find() ? m.group(1) : null;
    }

    static String setAttr(String tag, String name, String value) {
        Matcher m = Pattern.compile("(\\s" + Pattern.quote(name) + "\\s*=\\s*)(?:\"[^\"]*\"|'[^']*')").matcher(tag);
        if (m.find()) {
            return tag.substring(0, m.start()) + m.group(1) + "\"" + value + "\"" + tag.substring(m.end());
        }
        int end = tag.endsWith("/>") ? tag.length() - 2 : tag.length() - 1;
        String before = tag.substring(0, end).stripTrailing();
        return before + " " + name + "=\"" + value + "\"" + tag.substring(end);
    }

    private static String dir(String part) {
        int slash = part.lastIndexOf('/');
        return slash < 0 ? "" : part.substring(0, slash + 1);
    }

    private static String resolve(String base, String target) {
        if (target == null) {
            return null;
        }
        String path = target.startsWith("/") ? target.substring(1) : base + target;
        List<String> out = new ArrayList<>();
        for (String seg : path.split("/")) {
            if (seg.equals("..")) {
                if (!out.isEmpty()) {
                    out.remove(out.size() - 1);
                }
            } else if (!seg.isEmpty() && !seg.equals(".")) {
                out.add(seg);
            }
        }
        return String.join("/", out);
    }

    static String escape(String text) {
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                default -> {
                    if (c >= 0x20 || c == '\t' || c == '\n' || c == '\r') {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    static String unescape(String text) {
        if (text == null || text.indexOf('&') < 0) {
            return text;
        }
        Matcher m = Pattern.compile("&(#x[0-9A-Fa-f]+|#\\d+|amp|lt|gt|quot|apos);").matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String e = m.group(1);
            String r = switch (e) {
                case "amp" -> "&";
                case "lt" -> "<";
                case "gt" -> ">";
                case "quot" -> "\"";
                case "apos" -> "'";
                default -> new String(Character.toChars(e.startsWith("#x") ? Integer.parseInt(e.substring(2), 16)
                        : Integer.parseInt(e.substring(1))));
            };
            m.appendReplacement(sb, Matcher.quoteReplacement(r));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s.strip());
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** « B12 » → {colonne, ligne}, 1-based ; refus nommé si la référence est illisible. */
    public static int[] parseRef(String ref) {
        int[] rc = ref == null ? null : tryRef(ref.strip());
        if (rc == null) {
            throw new Refused("Référence de cellule illisible : « " + ref + " » (attendu : B12).");
        }
        return rc;
    }

    private static int[] tryRef(String ref) {
        Matcher m = REF.matcher(ref);
        if (!m.matches()) {
            return null;
        }
        int col = colIndex(m.group(1));
        long row = Long.parseLong(m.group(2));
        if (col < 1 || col > MAX_COL || row < 1 || row > MAX_ROW) {
            return null;
        }
        return new int[] {col, (int) row};
    }

    /** « A1:H40 » (ou « B5 ») → {col1, ligne1, col2, ligne2}. */
    static int[] parseRange(String range) {
        int[] box = tryRange(range.strip());
        if (box == null) {
            throw new Refused("Plage illisible : « " + range + " » (attendu : A1:H40).");
        }
        return box;
    }

    private static int[] tryRange(String range) {
        String[] ends = range.split(":");
        int[] a = tryRef(ends[0]);
        int[] b = ends.length > 1 ? tryRef(ends[1]) : a;
        if (a == null || b == null || ends.length > 2) {
            return null;
        }
        return new int[] {Math.min(a[0], b[0]), Math.min(a[1], b[1]), Math.max(a[0], b[0]), Math.max(a[1], b[1])};
    }

    static int colIndex(String letters) {
        int col = 0;
        for (char c : letters.toUpperCase(Locale.ROOT).toCharArray()) {
            if (c < 'A' || c > 'Z') {
                throw new Refused("Colonne illisible : « " + letters + " ».");
            }
            col = col * 26 + (c - 'A' + 1);
        }
        return col;
    }

    static String colName(int col) {
        StringBuilder sb = new StringBuilder();
        int n = col;
        while (n > 0) {
            int rem = (n - 1) % 26;
            sb.insert(0, (char) ('A' + rem));
            n = (n - 1) / 26;
        }
        return sb.toString();
    }
}
