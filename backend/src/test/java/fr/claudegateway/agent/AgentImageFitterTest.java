package fr.claudegateway.agent;

import static org.assertj.core.api.Assertions.assertThat;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Base64;
import java.util.Random;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;

/** F-310 / SF-310-01 : toute image part aux limites du fournisseur, toujours avec les mêmes octets. */
class AgentImageFitterTest {

    private static BufferedImage screenshot(int width, int height, int type) {
        BufferedImage image = new BufferedImage(width, height, type);
        Graphics2D g = image.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, width, height);
        g.setColor(Color.BLACK);
        g.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 22));
        for (int y = 40; y < height; y += 40) {
            g.drawString("ligne " + y + " statut=200 duree=128ms", 20, y);
        }
        g.dispose();
        return image;
    }

    private static byte[] bytes(BufferedImage image, String format) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertThat(ImageIO.write(image, format, out)).isTrue();
        return out.toByteArray();
    }

    private static AgentContentBlock.Image block(String mediaType, byte[] bytes) {
        return new AgentContentBlock.Image(mediaType, Base64.getEncoder().encodeToString(bytes));
    }

    private static BufferedImage read(AgentContentBlock block) throws IOException {
        return ImageIO.read(new ByteArrayInputStream(
                Base64.getDecoder().decode(((AgentContentBlock.Image) block).base64Data())));
    }

    @Test
    void anImageWithinTheLimitsIsReturnedUntouched() throws IOException {
        AgentContentBlock.Image atTheLimit = block("image/png",
                bytes(screenshot(3000, 1000, BufferedImage.TYPE_INT_RGB), "png"));
        assertThat(AgentImageFitter.fit(atTheLimit)).isSameAs(atTheLimit);
        AgentContentBlock.Image unknown = new AgentContentBlock.Image("image/png", "QUJD");
        assertThat(AgentImageFitter.fit(unknown)).isSameAs(unknown);
    }

    @Test
    void anImageJustAboveTheLimitIsReducedToWhatTheModelSees() throws IOException {
        // Le cas relevé en production : 3022 x 1744.
        AgentContentBlock.Image source = block("image/png",
                bytes(screenshot(3022, 1744, BufferedImage.TYPE_INT_RGB), "png"));

        AgentContentBlock fitted = AgentImageFitter.fit(source);

        AgentImageFitter.Size target = AgentImageFitter.nativeSize(3022, 1744);
        BufferedImage image = read(fitted);
        assertThat(((AgentContentBlock.Image) fitted).mediaType()).isEqualTo("image/png");
        assertThat(image.getWidth()).isEqualTo(target.width()).isBetween(2300, 2576);
        assertThat(image.getHeight()).isEqualTo(target.height());
        // Idempotent : la version rangée dans le ruban repart telle quelle.
        assertThat(AgentImageFitter.fit((AgentContentBlock.Image) fitted)).isSameAs(fitted);
    }

    @Test
    void theTargetSizeIsTheOneDocumentedByTheProvider() {
        // Exemples de la documentation du fournisseur, modèles à haute résolution.
        assertThat(AgentImageFitter.nativeSize(3840, 2160)).isEqualTo(new AgentImageFitter.Size(2576, 1449));
        assertThat(AgentImageFitter.nativeSize(2160, 3840)).isEqualTo(new AgentImageFitter.Size(1449, 2576));
        assertThat(AgentImageFitter.nativeSize(1920, 1080)).isEqualTo(new AgentImageFitter.Size(1920, 1080));
    }

    @Test
    void theSameImageAlwaysGivesTheSameBytes() throws IOException {
        byte[] png = bytes(screenshot(3200, 1800, BufferedImage.TYPE_INT_ARGB), "png");
        String first = ((AgentContentBlock.Image) AgentImageFitter.fit(block("image/png", png))).base64Data();
        // Chasse le résultat du cache : le second calcul est refait depuis la source.
        for (int i = 0; i < 40; i++) {
            AgentImageFitter.fit(block("image/png", noise(3001, 300, i)));
        }
        String second = ((AgentContentBlock.Image) AgentImageFitter.fit(block("image/png", png))).base64Data();
        assertThat(second).isNotSameAs(first).isEqualTo(first);
    }

    @Test
    void aHeavyImageIsBroughtUnderTheWeightLimit() throws IOException {
        // Bruit : incompressible, donc plus de 5 Mo même à des dimensions admises.
        AgentContentBlock.Image heavy = block("image/png", noise(2000, 1500, 7));
        assertThat(heavy.base64Data().length()).isGreaterThan(AgentImageFitter.MAX_BASE64_CHARS);

        AgentContentBlock.Image fitted = (AgentContentBlock.Image) AgentImageFitter.fit(heavy);

        assertThat(fitted.base64Data().length()).isLessThanOrEqualTo(AgentImageFitter.MAX_BASE64_CHARS);
        assertThat(fitted.mediaType()).isEqualTo("image/jpeg");
        assertThat(read(fitted).getWidth()).isEqualTo(2000);
    }

    @Test
    void aRotatedPhotoStaysUpright() throws IOException {
        // Capteur couché 4000 x 3000, haut de la photo à gauche de l'image stockée -> orientation 6 (à tourner de 90°).
        BufferedImage sensor = new BufferedImage(4000, 3000, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = sensor.createGraphics();
        g.setColor(Color.RED);
        g.fillRect(0, 0, 1000, 3000);
        g.dispose();
        byte[] jpeg = withOrientation(bytes(sensor, "jpg"), 6);
        assertThat(AgentImageFitter.exifOrientation(jpeg)).isEqualTo(6);

        BufferedImage fitted = read(AgentImageFitter.fit(block("image/jpeg", jpeg)));

        assertThat(fitted.getHeight()).isGreaterThan(fitted.getWidth());
        Color top = new Color(fitted.getRGB(fitted.getWidth() / 2, 50));
        Color bottom = new Color(fitted.getRGB(fitted.getWidth() / 2, fitted.getHeight() - 50));
        assertThat(top.getRed()).isGreaterThan(200);
        assertThat(bottom.getRed()).isLessThan(50);
    }

    @Test
    void aGiantImageIsReadWithoutFillingTheMemory() throws IOException {
        AgentContentBlock fitted = AgentImageFitter.fit(block("image/png",
                bytes(new BufferedImage(8000, 6000, BufferedImage.TYPE_BYTE_BINARY), "png")));
        assertThat(read(fitted).getWidth()).isLessThanOrEqualTo(2576);
    }

    @Test
    void anOversizedImageThatCannotBeDecodedBecomesANote() {
        // En-tête WebP étendu annonçant 4000 x 100, format que Java ne décode pas.
        byte[] webp = new byte[40];
        System.arraycopy("RIFF....WEBPVP8X".getBytes(), 0, webp, 0, 16);
        webp[24] = (byte) (3999 & 0xFF);
        webp[25] = (byte) (3999 >> 8);
        webp[27] = 99;

        AgentContentBlock fitted = AgentImageFitter.fit(block("image/webp", webp));

        assertThat(fitted).isInstanceOf(AgentContentBlock.Text.class);
        assertThat(((AgentContentBlock.Text) fitted).text()).contains("4000x100").contains("Image non transmise");
    }

    private static byte[] noise(int width, int height, long seed) throws IOException {
        Random random = new Random(seed);
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                image.setRGB(x, y, random.nextInt());
            }
        }
        return bytes(image, "png");
    }

    /** Glisse un segment EXIF minimal (orientation seule, gros-boutiste) après l'en-tête du JPEG. */
    private static byte[] withOrientation(byte[] jpeg, int orientation) {
        byte[] exif = {(byte) 0xFF, (byte) 0xE1, 0, 34, 'E', 'x', 'i', 'f', 0, 0, 'M', 'M', 0, 42, 0, 0, 0, 8, 0, 1,
                0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, (byte) orientation, 0, 0, 0, 0, 0, 0};
        byte[] out = new byte[jpeg.length + exif.length];
        System.arraycopy(jpeg, 0, out, 0, 2);
        System.arraycopy(exif, 0, out, 2, exif.length);
        System.arraycopy(jpeg, 2, out, 2 + exif.length, jpeg.length - 2);
        return out;
    }
}
