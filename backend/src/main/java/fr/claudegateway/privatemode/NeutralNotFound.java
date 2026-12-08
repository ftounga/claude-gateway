package fr.claudegateway.privatemode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import jakarta.servlet.http.HttpServletResponse;

/**
 * La <b>404 neutre</b> (F-289 / SF-289-02) : octet pour octet la page 404 intégrée de nginx avec
 * {@code server_tokens off} — celle que rend l'ingress pour un chemin inconnu, et le nginx du frontend (SF-289-04).
 * Un visiteur sans badge ne peut pas distinguer l'application d'un nginx vide.
 *
 * <p>Écrite AVANT Spring Security : aucun de ses en-têtes (X-Content-Type-Options, Cache-Control, Vary…) ne part.
 * Seuls {@code Content-Type: text/html} et {@code Content-Length}.</p>
 */
public final class NeutralNotFound {

    /** Le corps exact de nginx ({@code ngx_http_error_404_page} + {@code ngx_http_error_tail}), en CRLF. */
    public static final String BODY = "<html>\r\n"
            + "<head><title>404 Not Found</title></head>\r\n"
            + "<body>\r\n"
            + "<center><h1>404 Not Found</h1></center>\r\n"
            + "<hr><center>nginx</center>\r\n"
            + "</body>\r\n"
            + "</html>\r\n";

    private static final byte[] BYTES = BODY.getBytes(StandardCharsets.US_ASCII);

    private NeutralNotFound() {
    }

    /** Remplace tout ce que la réponse portait (si elle n'est pas encore partie) par la 404 neutre. */
    public static void write(HttpServletResponse response) throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.reset();
        response.setStatus(HttpServletResponse.SC_NOT_FOUND);
        response.setContentType("text/html");
        response.setContentLength(BYTES.length);
        response.getOutputStream().write(BYTES);
        response.flushBuffer();
    }
}
