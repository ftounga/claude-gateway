package fr.claudegateway.agent;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Met une image <b>aux limites du fournisseur</b> avant l'envoi (F-310 / SF-310-01). Un redimensionnement, rien
 * d'autre : aucune analyse.
 *
 * <p><b>Pourquoi.</b> Au-delà de 20 images dans une requête (images rejouées comprises), le fournisseur refuse
 * toute la requête si l'une d'elles dépasse {@value #MAX_SIDE_PX} px de côté. Un long fil finissait donc par
 * perdre ses tours pour une capture lue bien plus tôt.</p>
 *
 * <p><b>Toujours, pas seulement au-delà de 20 images</b> : sinon la même image changerait de forme en cours de fil,
 * et avec elle le préfixe en cache. Une image dans les limites est rendue <b>à l'identique</b> (même instance).</p>
 *
 * <p><b>Sans perte pour le modèle</b> : la taille cible est celle que le fournisseur calcule lui-même avant de
 * montrer l'image au modèle ({@value #NATIVE_EDGE_PX} px, {@value #NATIVE_TOKENS} carreaux de
 * {@value #PATCH_PX} px).</p>
 *
 * <p>Déterministe : mêmes octets en entrée, mêmes octets en sortie. Idempotent : une image réduite tient dans les
 * limites et repart telle quelle.</p>
 */
public final class AgentImageFitter {

    /** Côté maximal accepté quand la requête porte plus de 20 images. */
    public static final int MAX_SIDE_PX = 3_000;
    /** Poids maximal d'une image en base64 : la plus stricte des limites des canaux servis (Bedrock, 5 Mo). */
    public static final int MAX_BASE64_CHARS = 5_000_000;

    static final int NATIVE_EDGE_PX = 2_576;
    static final int NATIVE_TOKENS = 4_784;
    static final int PATCH_PX = 28;

    /** Au-delà, l'image est lue un pixel sur n : décoder 8 000 × 8 000 px coûterait 256 Mo de mémoire. */
    private static final long MAX_DECODED_PIXELS = 30_000_000L;
    /** Début de fichier suffisant pour lire les dimensions dans l'immense majorité des cas (multiple de 4). */
    private static final int HEADER_BASE64_CHARS = 64 * 1024;
    private static final float[] JPEG_QUALITIES = {0.92f, 0.85f, 0.75f};
    private static final int MAX_CACHED_CHARS = 24_000_000;

    private static final Logger log = LoggerFactory.getLogger(AgentImageFitter.class);

    /** Images déjà réduites, par empreinte : un tour renvoie la même image à chaque étape. */
    private static final Map<String, AgentContentBlock> CACHE = new LinkedHashMap<>(16, 0.75f, true);
    private static long cachedChars;

    private AgentImageFitter() {
    }

    /** Dimensions en pixels. */
    record Size(int width, int height) {
    }

    /**
     * L'image à envoyer : la même instance si elle tient dans les limites, sinon sa version réduite, ou une note
     * texte si elle est hors limites et illisible ici (l'envoyer ferait perdre le tour).
     */
    public static AgentContentBlock fit(AgentContentBlock.Image image) {
        String data = image.base64Data();
        if (data == null || data.isEmpty()) {
            return image;
        }
        Size size = sizeOf(data);
        boolean tooHeavy = data.length() > MAX_BASE64_CHARS;
        boolean tooLarge = size != null && (size.width() > MAX_SIDE_PX || size.height() > MAX_SIDE_PX);
        if (!tooHeavy && !tooLarge) {
            return image;
        }
        String key = fingerprint(image.mediaType(), data);
        // Une réduction à la fois : décoder une grande image coûte de la mémoire, et deux appels du même
        // tour demandent souvent la même.
        synchronized (CACHE) {
            AgentContentBlock known = CACHE.get(key);
            if (known == null) {
                known = reduced(image, size);
                remember(key, known);
            }
            return known;
        }
    }

    /** Jetons visuels d'une image une fois montrée au modèle ; le maximum si ses dimensions sont illisibles. */
    public static int visualTokens(AgentContentBlock.Image image) {
        Size size = image.base64Data() == null ? null : sizeOf(image.base64Data());
        if (size == null || size.width() <= 0 || size.height() <= 0) {
            return NATIVE_TOKENS;
        }
        Size shown = nativeSize(size.width(), size.height());
        return Math.ceilDiv(shown.width(), PATCH_PX) * Math.ceilDiv(shown.height(), PATCH_PX);
    }

    /** Note qui remplace une image que le modèle ne verra pas. */
    public static AgentContentBlock.Text omittedNote(String why) {
        return new AgentContentBlock.Text("[Image non transmise : " + why + ". Tu ne la vois pas : n'en décris pas le "
                + "contenu. Si tu en as besoin, convertis-la ou réduis-la (PNG ou JPEG, " + MAX_SIDE_PX
                + " px de côté au plus), puis relis-la.]");
    }

    private static AgentContentBlock reduced(AgentContentBlock.Image image, Size size) {
        String shown = size == null ? "dimensions inconnues" : size.width() + "x" + size.height() + " px";
        try {
            byte[] source = Base64.getDecoder().decode(image.base64Data());
            BufferedImage decoded = decode(source);
            if (decoded != null) {
                BufferedImage upright = oriented(decoded, exifOrientation(source));
                Size target = nativeSize(upright.getWidth(), upright.getHeight());
                AgentContentBlock.Image fitted = encode(resized(upright, target), image.mediaType());
                if (fitted != null) {
                    log.info("Image réduite avant envoi au modèle : {} -> {}x{} px.", shown, target.width(),
                            target.height());
                    return fitted;
                }
            }
        } catch (IOException | RuntimeException ex) {
            log.debug("Image illisible : {}", ex.getClass().getSimpleName());
        }
        log.warn("Image hors limites et illisible ici, remplacée par une note ({}, {}).", image.mediaType(), shown);
        return omittedNote("elle dépasse les limites du modèle (" + shown + ") et n'a pas pu être réduite");
    }

    // ------------------------------------------------------------------ taille cible

    /** Taille à laquelle le fournisseur montre l'image au modèle (algorithme de sa documentation). */
    static Size nativeSize(int width, int height) {
        if (fitsNative(width, height)) {
            return new Size(width, height);
        }
        if (height > width) {
            Size rotated = nativeSize(height, width);
            return new Size(rotated.height(), rotated.width());
        }
        double ratio = (double) width / height;
        int lo = 1;
        int hi = width;
        while (lo + 1 < hi) {
            int mid = (lo + hi) / 2;
            if (fitsNative(mid, shortEdge(mid, ratio))) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        return new Size(lo, shortEdge(lo, ratio));
    }

    private static boolean fitsNative(int width, int height) {
        int columns = Math.ceilDiv(width, PATCH_PX);
        int rows = Math.ceilDiv(height, PATCH_PX);
        return columns * PATCH_PX <= NATIVE_EDGE_PX && rows * PATCH_PX <= NATIVE_EDGE_PX
                && (long) columns * rows <= NATIVE_TOKENS;
    }

    private static int shortEdge(int longEdge, double ratio) {
        return Math.max((int) Math.rint(longEdge / ratio), 1);
    }

    // ------------------------------------------------------------------ lecture et écriture

    private static BufferedImage decode(byte[] source) throws IOException {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(source))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                return null;
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                long pixels = (long) reader.getWidth(0) * reader.getHeight(0);
                ImageReadParam param = reader.getDefaultReadParam();
                int step = 1;
                while (pixels / ((long) step * step) > MAX_DECODED_PIXELS) {
                    step++;
                }
                param.setSourceSubsampling(step, step, 0, 0);
                return reader.read(0, param);
            } finally {
                reader.dispose();
            }
        }
    }

    /** Réductions successives de moitié, puis bicubique : un texte fin reste net au lieu de se trouer. */
    private static BufferedImage resized(BufferedImage image, Size target) {
        int type = image.getColorModel().hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB;
        BufferedImage current = image;
        while (current.getWidth() >= 2 * target.width() && current.getHeight() >= 2 * target.height()) {
            current = drawn(current, current.getWidth() / 2, current.getHeight() / 2, type,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        }
        return drawn(current, target.width(), target.height(), type, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
    }

    private static BufferedImage drawn(BufferedImage image, int width, int height, int type, Object interpolation) {
        BufferedImage out = new BufferedImage(width, height, type);
        Graphics2D g = out.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, interpolation);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.drawImage(image, 0, 0, width, height, null);
        } finally {
            g.dispose();
        }
        return out;
    }

    /** PNG sans perte, sauf pour une source JPEG ou un PNG encore trop lourd ; {@code null} si rien ne tient. */
    private static AgentContentBlock.Image encode(BufferedImage image, String mediaType) throws IOException {
        if (!"image/jpeg".equals(mediaType)) {
            ByteArrayOutputStream png = new ByteArrayOutputStream();
            if (ImageIO.write(image, "png", png)) {
                String data = Base64.getEncoder().encodeToString(png.toByteArray());
                if (data.length() <= MAX_BASE64_CHARS) {
                    return new AgentContentBlock.Image("image/png", data);
                }
            }
        }
        BufferedImage opaque = opaque(image);
        for (float quality : JPEG_QUALITIES) {
            String data = Base64.getEncoder().encodeToString(jpeg(opaque, quality));
            if (data.length() <= MAX_BASE64_CHARS) {
                return new AgentContentBlock.Image("image/jpeg", data);
            }
        }
        return null;
    }

    private static BufferedImage opaque(BufferedImage image) {
        if (image.getType() == BufferedImage.TYPE_INT_RGB) {
            return image;
        }
        BufferedImage out = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        try {
            g.drawImage(image, 0, 0, java.awt.Color.WHITE, null);
        } finally {
            g.dispose();
        }
        return out;
    }

    private static byte[] jpeg(BufferedImage image, float quality) throws IOException {
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ImageOutputStream out = ImageIO.createImageOutputStream(bytes)) {
            writer.setOutput(out);
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(quality);
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
        return bytes.toByteArray();
    }

    // ------------------------------------------------------------------ orientation (photos)

    /** L'image remise à l'endroit : l'orientation EXIF disparaît au réencodage, il faut donc l'appliquer. */
    private static BufferedImage oriented(BufferedImage image, int orientation) {
        if (orientation < 2 || orientation > 8) {
            return image;
        }
        int w = image.getWidth();
        int h = image.getHeight();
        AffineTransform t = switch (orientation) {
            case 2 -> new AffineTransform(-1, 0, 0, 1, w, 0);
            case 3 -> new AffineTransform(-1, 0, 0, -1, w, h);
            case 4 -> new AffineTransform(1, 0, 0, -1, 0, h);
            case 5 -> new AffineTransform(0, 1, 1, 0, 0, 0);
            case 6 -> new AffineTransform(0, 1, -1, 0, h, 0);
            case 7 -> new AffineTransform(0, -1, -1, 0, h, w);
            default -> new AffineTransform(0, -1, 1, 0, 0, w);
        };
        boolean swapped = orientation >= 5;
        BufferedImage out = new BufferedImage(swapped ? h : w, swapped ? w : h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        try {
            g.drawImage(image, t, null);
        } finally {
            g.dispose();
        }
        return out;
    }

    /** Orientation EXIF d'un JPEG (1 à 8), ou 1 si elle est absente ou illisible. */
    static int exifOrientation(byte[] jpeg) {
        for (int at = 2; isMarker(jpeg, at);) {
            int marker = jpeg[at + 1] & 0xFF;
            int length = u16(jpeg, at + 2, false);
            if (marker == 0xDA || length < 2) {
                return 1;
            }
            int tiff = at + 10;
            if (marker == 0xE1 && tiff + 8 <= jpeg.length && jpeg[at + 4] == 'E' && jpeg[at + 5] == 'x') {
                return tiffOrientation(jpeg, tiff);
            }
            at += 2 + length;
        }
        return 1;
    }

    private static int tiffOrientation(byte[] bytes, int tiff) {
        boolean little = bytes[tiff] == 'I';
        long offset = little
                ? u16(bytes, tiff + 4, true) | (long) u16(bytes, tiff + 6, true) << 16
                : (long) u16(bytes, tiff + 4, false) << 16 | u16(bytes, tiff + 6, false);
        long directory = tiff + offset;
        if (directory + 2 > bytes.length) {
            return 1;
        }
        int entries = u16(bytes, (int) directory, little);
        for (int i = 0; i < entries; i++) {
            long entry = directory + 2 + 12L * i;
            if (entry + 12 > bytes.length) {
                return 1;
            }
            if (u16(bytes, (int) entry, little) == 0x0112) {
                return u16(bytes, (int) entry + 8, little);
            }
        }
        return 1;
    }

    // ------------------------------------------------------------------ dimensions

    /** Dimensions lues dans l'en-tête, sans décoder l'image ; {@code null} si elles sont illisibles. */
    static Size sizeOf(String base64) {
        try {
            if (base64.length() > HEADER_BASE64_CHARS) {
                Size size = sizeOf(Base64.getDecoder().decode(base64.substring(0, HEADER_BASE64_CHARS)));
                if (size != null) {
                    return size;
                }
            }
            return sizeOf(Base64.getDecoder().decode(base64));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static Size sizeOf(byte[] b) {
        if (b.length >= 24 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') {
            return new Size(u16(b, 16, false) << 16 | u16(b, 18, false), u16(b, 20, false) << 16 | u16(b, 22, false));
        }
        if (b.length >= 10 && b[0] == 'G' && b[1] == 'I' && b[2] == 'F') {
            return new Size(u16(b, 6, true), u16(b, 8, true));
        }
        if (b.length >= 30 && b[0] == 'R' && b[1] == 'I' && b[8] == 'W' && b[9] == 'E') {
            return webpSize(b);
        }
        if (b.length >= 4 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8) {
            return jpegSize(b);
        }
        return null;
    }

    private static Size webpSize(byte[] b) {
        return switch (b[15]) {
            case 'X' -> new Size(1 + (u16(b, 24, true) | (b[26] & 0xFF) << 16),
                    1 + (u16(b, 27, true) | (b[29] & 0xFF) << 16));
            case 'L' -> new Size(1 + (u16(b, 21, true) & 0x3FFF),
                    1 + ((b[22] & 0xC0) >> 6 | (b[23] & 0xFF) << 2 | (b[24] & 0x0F) << 10));
            case ' ' -> new Size(u16(b, 26, true) & 0x3FFF, u16(b, 28, true) & 0x3FFF);
            default -> null;
        };
    }

    private static Size jpegSize(byte[] b) {
        for (int at = 2; isMarker(b, at);) {
            int marker = b[at + 1] & 0xFF;
            boolean frame = marker >= 0xC0 && marker <= 0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC;
            if (frame) {
                return at + 9 <= b.length ? new Size(u16(b, at + 7, false), u16(b, at + 5, false)) : null;
            }
            int length = u16(b, at + 2, false);
            if (length < 2) {
                return null;
            }
            at += 2 + length;
        }
        return null;
    }

    private static boolean isMarker(byte[] b, int at) {
        return at >= 0 && at + 4 <= b.length && (b[at] & 0xFF) == 0xFF;
    }

    private static int u16(byte[] b, int at, boolean little) {
        int first = b[at] & 0xFF;
        int second = b[at + 1] & 0xFF;
        return little ? second << 8 | first : first << 8 | second;
    }

    // ------------------------------------------------------------------ cache

    private static void remember(String key, AgentContentBlock block) {
        CACHE.put(key, block);
        cachedChars += weight(block);
        for (Iterator<AgentContentBlock> it = CACHE.values().iterator(); cachedChars > MAX_CACHED_CHARS
                && it.hasNext();) {
            cachedChars -= weight(it.next());
            it.remove();
        }
    }

    private static long weight(AgentContentBlock block) {
        return block instanceof AgentContentBlock.Image image ? image.base64Data().length() : 0L;
    }

    private static String fingerprint(String mediaType, String data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(String.valueOf(mediaType).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest.digest(data.getBytes(StandardCharsets.ISO_8859_1)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
