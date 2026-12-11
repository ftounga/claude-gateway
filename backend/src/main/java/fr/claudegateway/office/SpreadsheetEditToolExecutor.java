package fr.claudegateway.office;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;

import fr.claudegateway.atelier.ProjectFileDeposit;
import fr.claudegateway.atelier.ProjectFileNames;
import fr.claudegateway.atelier.ProjectFileRead;
import fr.claudegateway.atelier.Workspace;

/**
 * <b>Exécute {@code read_spreadsheet} et {@code edit_spreadsheet}</b> (F-297 / SF-297-01) : lit le classeur
 * <b>dans le projet</b> (poste ou hébergé, sous l'isolation du tour), le lit ou le modifie par {@link XlsxSurgery},
 * et redépose le résultat. Le diff cellule par cellule part vers l'agent, qui le montre à l'utilisateur.
 *
 * <p>Aucune nouvelle capacité du runner : la lecture et l'écriture binaires par tranches existent depuis F-115.</p>
 */
@Component
public class SpreadsheetEditToolExecutor {

    /** Borne de lecture d'un classeur. */
    static final long MAX_BYTES = 50L * 1024 * 1024;
    /** Lignes de diff rendues au plus (le reste est compté). */
    static final int MAX_DIFF_LINES = 200;
    /** Cellules rendues au plus par une lecture. */
    static final int MAX_READ_CELLS = 600;
    static final int MAX_FOUND = 40;

    private static final List<String> EXTENSIONS = List.of("xlsx", "xlsm", "xltx", "xltm");

    private final ProjectFileRead reader;
    private final ProjectFileDeposit deposit;

    public SpreadsheetEditToolExecutor(ProjectFileRead reader, ProjectFileDeposit deposit) {
        this.reader = reader;
        this.deposit = deposit;
    }

    /** Le résultat rendu à la boucle. */
    public record Outcome(String content, boolean error) {

        static Outcome error(String message) {
            return new Outcome(message, true);
        }
    }

    public Outcome execute(UUID userId, Workspace workspace, String callId, String tool, JsonNode input) {
        String path = text(input, "path");
        String refused = refuse(path);
        if (refused != null) {
            return Outcome.error(refused);
        }
        ProjectFileRead.Read read = reader.read(userId, workspace, callId, path, MAX_BYTES, tool);
        if (read.failed()) {
            return Outcome.error("Classeur « " + path + " » illisible : " + read.error());
        }
        try {
            return SpreadsheetEditToolCatalog.READ_SPREADSHEET.equals(tool) ? read(path, read.content(), input)
                    : edit(userId, workspace, callId, tool, path, read.content(), input);
        } catch (XlsxSurgery.Refused e) {
            return Outcome.error(e.getMessage());
        } catch (RuntimeException e) {
            return Outcome.error("Classeur « " + path + " » non traité : " + e.getClass().getSimpleName()
                    + ". Rien n'a été écrit.");
        }
    }

    private Outcome read(String path, byte[] bytes, JsonNode input) {
        StringBuilder out = new StringBuilder("Classeur « ").append(path).append(" » :\n");
        for (XlsxSurgery.SheetInfo sheet : XlsxSurgery.sheets(bytes)) {
            out.append("- feuille « ").append(sheet.name()).append(" »")
                    .append(sheet.dimension() == null ? "" : " (" + sheet.dimension() + ")");
            if (!sheet.tables().isEmpty()) {
                out.append(", tableaux : ").append(String.join(", ", sheet.tables()));
            }
            out.append('\n');
        }
        String sheet = text(input, "sheet");
        String find = text(input, "find");
        if (!find.isEmpty()) {
            List<XlsxSurgery.Change> found = XlsxSurgery.find(bytes, sheet, find, MAX_FOUND);
            out.append("\n« ").append(find).append(" » : ").append(found.size())
                    .append(found.size() >= MAX_FOUND ? "+ " : " ").append("cellule(s)\n");
            for (XlsxSurgery.Change hit : found) {
                int row = XlsxSurgery.parseRef(hit.ref())[1];
                out.append(hit.sheet()).append('!').append(hit.ref()).append(" — ligne ").append(row).append(" : ");
                appendCells(out, XlsxSurgery.cells(bytes, hit.sheet(), "A" + row + ":XFD" + row, 60));
                out.append('\n');
            }
            return new Outcome(out.toString(), false);
        }
        List<XlsxSurgery.CellValue> cells = XlsxSurgery.cells(bytes, sheet, text(input, "range"),
                MAX_READ_CELLS);
        out.append("\nCellules non vides").append(sheet.isEmpty() ? "" : " de « " + sheet + " »")
                .append(text(input, "range").isEmpty() ? "" : " (" + text(input, "range") + ")").append(" :\n");
        int currentRow = -1;
        List<XlsxSurgery.CellValue> line = new ArrayList<>();
        for (XlsxSurgery.CellValue cell : cells) {
            if (cell.row() != currentRow && !line.isEmpty()) {
                out.append(currentRow).append(" : ");
                appendCells(out, line);
                out.append('\n');
                line.clear();
            }
            currentRow = cell.row();
            line.add(cell);
        }
        if (!line.isEmpty()) {
            out.append(currentRow).append(" : ");
            appendCells(out, line);
            out.append('\n');
        }
        if (cells.size() >= MAX_READ_CELLS) {
            out.append("(lecture bornée à ").append(MAX_READ_CELLS).append(" cellules : précise « range »)\n");
        }
        return new Outcome(out.toString(), false);
    }

    private static void appendCells(StringBuilder out, List<XlsxSurgery.CellValue> cells) {
        List<String> parts = new ArrayList<>();
        for (XlsxSurgery.CellValue c : cells) {
            parts.add(c.ref() + "=" + quote(c.display()));
        }
        out.append(String.join(" | ", parts));
    }

    private Outcome edit(UUID userId, Workspace workspace, String callId, String tool, String path, byte[] bytes,
            JsonNode input) {
        String extension = extension(path);
        String output = text(input, "output");
        if (output.isEmpty()) {
            output = path.substring(0, path.length() - extension.length() - 1) + "-maj." + extension;
        }
        String refusedOut = ProjectFileNames.refusePath(output, "de sortie");
        if (refusedOut != null) {
            return Outcome.error(refusedOut);
        }
        if (!extension(output).equals(extension)) {
            return Outcome.error("Le classeur écrit doit garder l'extension ." + extension + " de la source "
                    + "(sinon Excel refuse de l'ouvrir).");
        }
        List<XlsxSurgery.CellEdit> edits = new ArrayList<>();
        JsonNode set = input.path("set_cells");
        if (!set.isMissingNode() && !set.isNull() && !set.isArray()) {
            return Outcome.error("set_cells doit être une liste [{sheet, ref, value}].");
        }
        for (JsonNode cell : set) {
            if (!cell.has("value")) {
                return Outcome.error("set_cells : « value » manque pour " + cell.path("ref").asText("?")
                        + " (null pour vider la cellule).");
            }
            edits.add(new XlsxSurgery.CellEdit(cell.path("sheet").asText(""), cell.path("ref").asText(""),
                    cell.get("value")));
        }
        List<XlsxSurgery.RowAppend> appends = new ArrayList<>();
        JsonNode append = input.path("append_rows");
        if (append.isObject()) {
            List<List<JsonNode>> rows = new ArrayList<>();
            for (JsonNode row : append.path("rows")) {
                if (!row.isArray()) {
                    return Outcome.error("append_rows.rows : chaque ligne est une liste de valeurs.");
                }
                List<JsonNode> values = new ArrayList<>();
                row.forEach(values::add);
                rows.add(values);
            }
            appends.add(new XlsxSurgery.RowAppend(append.path("sheet").asText(""), append.path("table").asText(""),
                    append.path("start_column").asText(""), rows));
        }

        XlsxSurgery.Result result = XlsxSurgery.edit(bytes, edits, appends);

        String target = workspace.isRunnerTarget() ? output
                : ProjectFileNames.clean(output, "", extension, "classeur");
        String deposited = deposit.deposit(userId, workspace, callId, target, result.bytes(),
                contentType(extension), tool);
        if (deposited == null) {
            return Outcome.error("Classeur modifié (" + result.changes().size() + " cellule(s)), mais son écriture "
                    + "dans « " + target + " » a échoué. Si le fichier est ouvert dans Excel, demande de le fermer, "
                    + "puis réessaie.");
        }
        return new Outcome(report(path, deposited, output.equals(path), result), false);
    }

    static String report(String source, String deposited, boolean overwritten, XlsxSurgery.Result result) {
        StringBuilder out = new StringBuilder();
        out.append("Classeur modifié par la gateway et écrit sous « ").append(deposited).append(" »")
                .append(overwritten ? " (l'original est remplacé)" : " (source « " + source + " » intacte)")
                .append(". Rien n'a été installé sur la machine.\n\n");
        out.append("DIFF cellule par cellule (").append(result.changes().size()).append(") — montre-le à "
                + "l'utilisateur :\n");
        Map<String, Integer> perSheet = new LinkedHashMap<>();
        int shown = 0;
        for (XlsxSurgery.Change c : result.changes()) {
            perSheet.merge(c.sheet(), 1, Integer::sum);
            if (shown++ < MAX_DIFF_LINES) {
                out.append(c.sheet()).append('!').append(c.ref()).append(" : ")
                        .append(c.before().isEmpty() ? "(vide)" : quote(c.before())).append(" → ")
                        .append(c.after().isEmpty() ? "(vide)" : quote(c.after())).append('\n');
            }
        }
        if (result.changes().size() > MAX_DIFF_LINES) {
            out.append("… et ").append(result.changes().size() - MAX_DIFF_LINES).append(" autre(s).\n");
        }
        out.append("\nFIDÉLITÉ (relu après écriture) : ").append(result.unchangedParts()).append(" partie(s) sur ")
                .append(result.totalParts()).append(" inchangée(s) à l'octet ; modifiée(s) : ")
                .append(String.join(", ", result.changedParts())).append(".\n");
        for (String note : result.notes()) {
            out.append("- ").append(note).append('\n');
        }
        return out.toString();
    }

    private static String quote(String value) {
        String v = value.length() > 120 ? value.substring(0, 117) + "…" : value;
        return "« " + v.replace('\n', ' ') + " »";
    }

    private static String refuse(String path) {
        String refused = ProjectFileNames.refusePath(path, "de classeur");
        if (refused != null) {
            return refused;
        }
        if (!EXTENSIONS.contains(extension(path))) {
            return "« " + path + " » n'est pas un classeur Excel moderne (.xlsx, .xlsm, .xltx, .xltm). Un .xls ou "
                    + ".xlsb doit d'abord être enregistré en .xlsx dans Excel.";
        }
        return null;
    }

    private static String extension(String path) {
        int dot = path.lastIndexOf('.');
        return dot < 0 ? "" : path.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static String contentType(String extension) {
        return switch (extension) {
            case "xlsm" -> "application/vnd.ms-excel.sheet.macroEnabled.12";
            case "xltx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.template";
            case "xltm" -> "application/vnd.ms-excel.template.macroEnabled.12";
            default -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
        };
    }

    /** Titre lisible pour l'étape et le journal. */
    public static String auditTarget(JsonNode input) {
        String path = text(input, "path");
        return path.isEmpty() ? "classeur" : path;
    }

    private static String text(JsonNode input, String field) {
        if (input == null) {
            return "";
        }
        JsonNode node = input.path(field);
        return node.isTextual() ? node.asText().strip() : "";
    }
}
