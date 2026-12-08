package fr.claudegateway.privatemode;

import java.util.Map;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

/**
 * Un QR code en SVG (F-289 / SF-289-03), pour le lien d'ajout d'un appareil : un seul {@code <path>} noir sur blanc,
 * marge de 2 modules, sans script ni lien externe. Pur.
 */
public final class QrSvg {

    private static final int QUIET_ZONE = 2;

    private QrSvg() {
    }

    /** Le QR code de {@code text}, niveau de correction M. */
    public static String render(String text) {
        BitMatrix matrix;
        try {
            matrix = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, Map.of(
                    EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M,
                    EncodeHintType.MARGIN, 0,
                    EncodeHintType.CHARACTER_SET, "UTF-8"));
        } catch (WriterException e) {
            throw new IllegalArgumentException("QR code impossible pour ce texte", e);
        }
        int size = matrix.getWidth();
        int total = size + 2 * QUIET_ZONE;
        StringBuilder path = new StringBuilder();
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                if (matrix.get(x, y)) {
                    path.append('M').append(x + QUIET_ZONE).append(' ').append(y + QUIET_ZONE).append("h1v1h-1z");
                }
            }
        }
        return "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 " + total + " " + total
                + "\" shape-rendering=\"crispEdges\"><rect width=\"" + total + "\" height=\"" + total
                + "\" fill=\"#FFFFFF\"/><path fill=\"#0B1020\" d=\"" + path + "\"/></svg>";
    }
}
