package fr.claudegateway.office;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;

import fr.claudegateway.agent.AgentTool;
import fr.claudegateway.atelier.Workspace;

/**
 * <b>Lire et modifier un classeur Excel EXISTANT</b> (F-297 / SF-297-01) : {@code read_spreadsheet} et
 * {@code edit_spreadsheet}. Le fichier est lu dans le projet, modifié <b>par la gateway</b> de façon chirurgicale
 * ({@link XlsxSurgery}), puis redéposé : le poste n'installe rien (ni openpyxl, ni pip).
 *
 * <p>Ouverts à tout tour qui a un sujet : aucun service externe derrière, rien à configurer.</p>
 */
@Component
public class SpreadsheetEditToolCatalog {

    public static final String READ_SPREADSHEET = "read_spreadsheet";
    public static final String EDIT_SPREADSHEET = "edit_spreadsheet";

    /** Doctrine ajoutée à la consigne. <b>Texte fixe</b> : le préfixe système reste stable (cache). */
    public static final String GUIDE = "--- Classeurs Excel existants (lus et modifiés par la gateway) ---\n"
            + "Pour LIRE un .xlsx/.xlsm du projet : " + READ_SPREADSHEET + " (feuilles, tableaux, cellules d'une "
            + "plage, ou « find » pour trouver la ligne d'un libellé). Pour le MODIFIER : " + EDIT_SPREADSHEET
            + " — « set_cells » écrit des cellules précises (B12), « append_rows » ajoute des lignes en bas d'un "
            + "tableau. Tout le reste du fichier (feuilles, mises en forme, validations, commentaires, tableaux "
            + "croisés, étiquette de confidentialité) est conservé à l'octet. Ne décompresse pas le XML à la main "
            + "et n'installe RIEN (openpyxl, pip).\n"
            + "MÉTHODE : lis d'abord (find), écris ensuite, puis MONTRE à l'utilisateur le diff avant/après rendu "
            + "par l'outil. Le résultat va par défaut dans une COPIE « <nom>-maj.xlsx » ; n'écrase l'original "
            + "(output = path) que si l'utilisateur le demande. Nombres en nombres ; « =… » écrit une formule ; "
            + "null vide la cellule.";

    /** Vrai si ce nom d'outil est l'un des deux. */
    public static boolean isSpreadsheetEditTool(String tool) {
        return READ_SPREADSHEET.equals(tool) || EDIT_SPREADSHEET.equals(tool);
    }

    /** Vrai si les outils sont ouverts pour ce tour. */
    public boolean isOpenFor(UUID userId, Workspace workspace) {
        return userId != null && workspace != null;
    }

    /** Les outils à donner à l'agent pour ce tour, ou la liste vide. */
    public List<AgentTool> toolsFor(UUID userId, Workspace workspace) {
        return isOpenFor(userId, workspace) ? List.of(read(), edit()) : List.of();
    }

    static AgentTool read() {
        return new AgentTool(READ_SPREADSHEET,
                "LIT un classeur Excel (.xlsx/.xlsm) du projet, côté gateway : la liste des feuilles et des "
                        + "tableaux, les cellules non vides d'une plage (avec leur référence), ou les cellules "
                        + "qui contiennent un texte (« find »). N'installe rien. GRATUIT.",
                Map.of("type", "object",
                        "properties", Map.of(
                                "path", Map.of("type", "string",
                                        "description", "Chemin du classeur dans le projet (relatif)."),
                                "sheet", Map.of("type", "string",
                                        "description", "Feuille à lire ; la première sinon."),
                                "range", Map.of("type", "string",
                                        "description", "Plage à lire, ex. A1:H40 ; toute la feuille sinon "
                                                + "(bornée)."),
                                "find", Map.of("type", "string",
                                        "description", "Texte à chercher (casse ignorée) ; rend les cellules "
                                                + "trouvées ET le contenu de leur ligne.")),
                        "required", List.of("path")));
    }

    static AgentTool edit() {
        Map<String, Object> value = Map.of("description",
                "Nombre, texte, booléen, ou null pour vider ; un texte qui commence par « = » est une formule.");
        return new AgentTool(EDIT_SPREADSHEET,
                "MODIFIE un classeur Excel EXISTANT du projet, côté gateway, de façon chirurgicale : seules les "
                        + "cellules visées changent, tout le reste est conservé (mises en forme, validations, "
                        + "commentaires, tableaux croisés, étiquette de confidentialité). Rend le diff cellule par "
                        + "cellule avant/après. Écrit par défaut une COPIE « <nom>-maj.xlsx ». N'installe rien.",
                Map.of("type", "object",
                        "properties", Map.of(
                                "path", Map.of("type", "string",
                                        "description", "Chemin du classeur source dans le projet (relatif)."),
                                "output", Map.of("type", "string",
                                        "description", "Chemin du classeur écrit ; « <nom>-maj.xlsx » à côté de "
                                                + "la source sinon. Donner le même chemin que « path » ÉCRASE "
                                                + "l'original : seulement si l'utilisateur le demande."),
                                "set_cells", Map.of("type", "array",
                                        "description", "Cellules à écrire.",
                                        "items", Map.of("type", "object",
                                                "properties", Map.of(
                                                        "sheet", Map.of("type", "string",
                                                                "description", "Feuille ; la première sinon."),
                                                        "ref", Map.of("type", "string",
                                                                "description", "Référence A1, ex. B12."),
                                                        "value", value),
                                                "required", List.of("ref", "value"))),
                                "append_rows", Map.of("type", "object",
                                        "description", "Lignes à ajouter en bas d'un tableau Excel (étendu) ou, "
                                                + "à défaut, sous la dernière ligne remplie de la feuille. Le "
                                                + "style de la dernière ligne est repris.",
                                        "properties", Map.of(
                                                "sheet", Map.of("type", "string"),
                                                "table", Map.of("type", "string",
                                                        "description", "Nom du tableau Excel ; requis si la "
                                                                + "feuille en a plusieurs."),
                                                "start_column", Map.of("type", "string",
                                                        "description", "Première colonne (sans tableau) ; A "
                                                                + "sinon."),
                                                "rows", Map.of("type", "array",
                                                        "description", "Les lignes, chacune une liste de valeurs "
                                                                + "dans l'ordre des colonnes.",
                                                        "items", Map.of("type", "array"))),
                                        "required", List.of("rows"))),
                        "required", List.of("path")));
    }
}
