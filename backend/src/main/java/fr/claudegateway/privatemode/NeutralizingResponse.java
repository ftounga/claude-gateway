package fr.claudegateway.privatemode;

import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;

/**
 * L'enveloppe d'un chemin <b>exempté</b> sans badge (F-289 / SF-289-02) : tant que la suite répond un succès, tout
 * passe tel quel (flux compris) ; dès qu'elle pose un statut ≥ 400, le statut et le corps d'erreur sont retenus, et la
 * garde écrit ensuite la 404 neutre ({@link #isBlocked()}). Le JSON d'erreur d'un jeton refusé ne part jamais.
 */
class NeutralizingResponse extends HttpServletResponseWrapper {

    private volatile boolean blocked;
    private ServletOutputStream stream;
    private PrintWriter writer;

    NeutralizingResponse(HttpServletResponse response) {
        super(response);
    }

    boolean isBlocked() {
        return blocked;
    }

    /** En fin de suite réussie : vide le tampon du {@link PrintWriter} rendu par l'enveloppe (rien si bloquée). */
    void flushIfPassing() {
        if (!blocked && writer != null) {
            writer.flush();
        }
    }

    @Override
    public void setStatus(int sc) {
        if (sc >= 400) {
            blocked = true;
            return;
        }
        super.setStatus(sc);
    }

    @Override
    public void sendError(int sc) {
        blocked = true;
    }

    @Override
    public void sendError(int sc, String msg) {
        blocked = true;
    }

    @Override
    public void flushBuffer() throws IOException {
        if (!blocked) {
            super.flushBuffer();
        }
    }

    @Override
    public ServletOutputStream getOutputStream() throws IOException {
        if (stream == null) {
            ServletOutputStream delegate = super.getOutputStream();
            stream = new GuardedStream(delegate);
        }
        return stream;
    }

    @Override
    public PrintWriter getWriter() throws IOException {
        if (writer == null) {
            String encoding = getCharacterEncoding();
            Charset charset = encoding == null ? StandardCharsets.ISO_8859_1 : Charset.forName(encoding);
            writer = new PrintWriter(new OutputStreamWriter(getOutputStream(), charset));
        }
        return writer;
    }

    /** Laisse passer tant que la réponse n'est pas bloquée ; ensuite, avale. */
    private final class GuardedStream extends ServletOutputStream {

        private final ServletOutputStream delegate;

        GuardedStream(ServletOutputStream delegate) {
            this.delegate = delegate;
        }

        @Override
        public void write(int b) throws IOException {
            if (!blocked) {
                delegate.write(b);
            }
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            if (!blocked) {
                delegate.write(b, off, len);
            }
        }

        @Override
        public void flush() throws IOException {
            if (!blocked) {
                delegate.flush();
            }
        }

        @Override
        public void close() throws IOException {
            if (!blocked) {
                delegate.close();
            }
        }

        @Override
        public boolean isReady() {
            return delegate.isReady();
        }

        @Override
        public void setWriteListener(WriteListener writeListener) {
            delegate.setWriteListener(writeListener);
        }
    }
}
