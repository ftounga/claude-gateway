package fr.claudegateway.atelier.documents;

/**
 * Les types de documents rangés dans l'espace Documents du sujet (F-281 / SF-281-01). L'extension et le type MIME
 * se déduisent du type, jamais d'un champ libre.
 */
public enum GeneratedDocumentKind {

    PDF("pdf", "application/pdf"),
    DOCX("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    XLSX("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    private final String extension;
    private final String contentType;

    GeneratedDocumentKind(String extension, String contentType) {
        this.extension = extension;
        this.contentType = contentType;
    }

    /** L'extension, sans point. */
    public String extension() {
        return extension;
    }

    /** Le type MIME servi. */
    public String contentType() {
        return contentType;
    }
}
