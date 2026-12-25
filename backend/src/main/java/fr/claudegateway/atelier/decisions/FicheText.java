package fr.claudegateway.atelier.decisions;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;

import fr.claudegateway.runner.exec.RunnerToolGateway.Insertion;

/**
 * <b>Une fiche telle qu'elle est sur le poste</b> (F-311 / SF-311-03), lue octet par octet : ses lignes et leurs
 * positions, son jeu de caractères, sa fin de ligne. Elle sait dire <b>où insérer</b> ; elle ne modifie rien. Une
 * ligne ajoutée suit l'encodage et la fin de ligne du fichier, et tout octet d'origine reste en place.
 */
final class FicheText {

    static final String SECTION = "Décisions notées automatiquement";
    static final String HEADING = "## " + SECTION;
    private static final Pattern TABLE_RULE = Pattern.compile("[|:\\-\\s]+");

    /** Une ligne : sa fin utile (avant la fin de ligne) et le début de la suivante, en octets. */
    record Line(int start, int end, int next, String text, boolean code) {
    }

    private final byte[] bytes;
    private final Charset charset;
    private final String eol;
    private final List<Line> lines;

    private FicheText(byte[] bytes, Charset charset, String eol, List<Line> lines) {
        this.bytes = bytes;
        this.charset = charset;
        this.eol = eol;
        this.lines = lines;
    }

    /** @throws IllegalArgumentException ce n'est pas un texte qu'on sait compléter sans risque (UTF-16, binaire) */
    static FicheText of(byte[] bytes) {
        for (byte b : bytes) {
            if (b == 0) {
                throw new IllegalArgumentException("encodage de la fiche non pris en charge");
            }
        }
        if (bytes.length >= 2 && ((bytes[0] == (byte) 0xFF && bytes[1] == (byte) 0xFE)
                || (bytes[0] == (byte) 0xFE && bytes[1] == (byte) 0xFF))) {
            throw new IllegalArgumentException("encodage de la fiche non pris en charge");
        }
        Charset charset = charsetOf(bytes);
        int from = bytes.length >= 3 && bytes[0] == (byte) 0xEF && bytes[1] == (byte) 0xBB && bytes[2] == (byte) 0xBF
                ? 3 : 0;
        List<Line> lines = new ArrayList<>();
        int crlf = 0;
        boolean code = false;
        while (from < bytes.length) {
            int newline = from;
            while (newline < bytes.length && bytes[newline] != '\n') {
                newline++;
            }
            int end = newline < bytes.length && newline > from && bytes[newline - 1] == '\r' ? newline - 1 : newline;
            crlf += newline < bytes.length && end < newline ? 1 : 0;
            int next = Math.min(bytes.length, newline + 1);
            String text = new String(bytes, from, end - from, charset);
            boolean fence = text.stripLeading().startsWith("```") || text.stripLeading().startsWith("~~~");
            lines.add(new Line(from, end, next, text, code || fence));
            code = fence != code;
            from = next;
        }
        return new FicheText(bytes, charset, crlf * 2 > lines.size() ? "\r\n" : "\n", List.copyOf(lines));
    }

    private static Charset charsetOf(byte[] bytes) {
        try {
            StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes));
            return StandardCharsets.UTF_8;
        } catch (CharacterCodingException e) {
            return Charset.forName("windows-1252");
        }
    }

    List<Line> lines() {
        return lines;
    }

    String text() {
        return new String(bytes, charset);
    }

    String sha256() {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Le texte tel que ce fichier pourra le porter : Windows-1252 n'a ni flèche ni « ≥ ». Relire la fiche doit rendre
     * exactement ce qu'on y a écrit, sinon une note déjà écrite ne se reconnaît plus.
     */
    String writable(String text) {
        if (charset.equals(StandardCharsets.UTF_8)) {
            return text;
        }
        String plain = text.replace("→", "->").replace("≥", ">=").replace("≤", "<=").replace("≠", "!=")
                .replace('\u202F', '\u00A0').replace('\u2011', '-');
        return new String(plain.getBytes(charset), charset);
    }

    /** La ligne porte-t-elle déjà une marque de correction ? */
    static boolean marked(String line) {
        return line.contains("voir « " + SECTION + " »");
    }

    /**
     * Où insérer.
     *
     * @param added lignes de la section, dans l'ordre d'affichage
     * @param stale rangs (à partir de 0) des lignes contredites
     * @param mark  marque posée en fin de chacune
     */
    List<Insertion> insertions(List<String> added, Collection<Integer> stale, String mark) {
        List<Insertion> out = new ArrayList<>();
        if (!added.isEmpty()) {
            out.add(section(added));
        }
        for (int i : stale) {
            Line line = lines.get(i);
            String text = line.text().strip();
            if (text.isEmpty() || text.startsWith("#") || line.code() || marked(text)
                    || TABLE_RULE.matcher(text).matches()) {
                continue;
            }
            int at = line.end();
            if (text.startsWith("|") && text.length() > 1 && text.endsWith("|")) {
                while (bytes[at - 1] != '|') {
                    at--;
                }
                at--;
            }
            out.add(new Insertion(at, (" " + mark).getBytes(charset)));
        }
        // À position égale, l'ordre de la liste vaut : la marque d'une ligne passe avant la section qui la suit.
        out.sort(Comparator.comparingInt(Insertion::at));
        return out;
    }

    private Insertion section(List<String> added) {
        String block = String.join(eol, added) + eol;
        int headings = 0;
        for (int i = 0; i < lines.size(); i++) {
            Line line = lines.get(i);
            if (line.code() || !line.text().startsWith("## ")) {
                continue;
            }
            if (line.text().strip().equals(HEADING)) {
                Line after = i + 1 < lines.size() && lines.get(i + 1).text().isBlank() ? lines.get(i + 1) : line;
                return at(after.next(), block);
            }
        }
        for (Line line : lines) {
            if (!line.code() && line.text().startsWith("## ") && ++headings == 2) {
                return at(line.start(), HEADING + eol + eol + block + eol);
            }
        }
        return at(bytes.length, (bytes.length == 0 ? "" : eol) + HEADING + eol + eol + block);
    }

    /** À la toute fin d'un fichier sans fin de ligne, on en pose une d'abord. */
    private Insertion at(int position, String text) {
        boolean open = position == bytes.length && bytes.length > 0 && bytes[bytes.length - 1] != '\n';
        return new Insertion(position, ((open ? eol : "") + text).getBytes(charset));
    }

    /** Le fichier tel qu'il sera, pour la copie en base. */
    String after(List<Insertion> insertions) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int done = 0;
        for (Insertion insertion : insertions) {
            out.write(bytes, done, insertion.at() - done);
            out.writeBytes(insertion.bytes());
            done = insertion.at();
        }
        out.write(bytes, done, bytes.length - done);
        return new String(out.toByteArray(), charset);
    }
}
