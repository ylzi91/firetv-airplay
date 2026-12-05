import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.font.FontRenderContext;
import java.awt.geom.AffineTransform;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.File;
import javax.imageio.ImageIO;

/**
 * Disegna icona e banner di FuocoAriaTv (una fiamma con tre soffi d'aria).
 * Uso, dalla cartella del progetto:  java -Djava.awt.headless=true tools/art/MakeArt.java .
 */
public class MakeArt {
    static final Color NIGHT = new Color(0x0B1020);
    static final Color DUSK = new Color(0x2B1A45);
    static final Color EMBER = new Color(0xFF4F1F);
    static final Color GOLD = new Color(0xFFC53D);
    static final Color GLOW = new Color(0xFFE9A8);
    static final Color AIR = new Color(0x7FD4FF);

    public static void main(String[] args) throws Exception {
        File root = new File(args[0]);
        File res = new File(root, "app/src/main/res");

        String[] densities = {"mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi"};
        int[] sizes = {48, 72, 96, 144, 192};
        for (int i = 0; i < sizes.length; i++) {
            save(icon(sizes[i]), new File(res, "mipmap-" + densities[i] + "/ic_launcher.png"));
        }
        save(banner(320, 180), new File(res, "drawable-xhdpi/banner.png"));

        File store = new File(root, "store/art");
        save(icon(512), new File(store, "icon-512.png"));
        save(icon(114), new File(store, "icon-114.png"));
        save(storeBanner(), new File(store, "banner-1280x720.png"));
        save(storeBackground(), new File(store, "background-1920x1080.png"));
    }

    /**
     * Immagine di sfondo 1920x1080 per la scheda Fire TV: resta dietro al testo che Amazon
     * sovrappone, quindi il marchio va tenuto piccolo e fuori dal centro, ma comunque entro
     * l'area sicura 1214x830.
     */
    static BufferedImage storeBackground() {
        int width = 1920;
        int height = 1080;
        int safeWidth = 1214;
        int safeHeight = 830;
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = canvas(image);
        background(g, width, height);
        double markSize = safeHeight * 0.32;
        double x = (width + safeWidth) / 2.0 - markSize * 1.15;
        double y = (height + safeHeight) / 2.0 - markSize * 1.15;
        mark(g, x, y, markSize);
        g.dispose();
        return image;
    }

    /** Banner 1280x720 per la scheda dello store: sfondo opaco, marchio entro l'area sicura. */
    static BufferedImage storeBanner() {
        int width = 1280;
        int height = 720;
        // area sicura indicata da Amazon per l'icona Fire TV 1280x720
        int safeWidth = 882;
        int safeHeight = 448;
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = canvas(image);
        background(g, width, height);
        lockup(g, width / 2.0, height / 2.0, safeWidth * 0.80, safeHeight * 0.46);
        g.dispose();
        return image;
    }

    static void save(BufferedImage image, File file) throws Exception {
        file.getParentFile().mkdirs();
        ImageIO.write(image, "png", file);
    }

    static Graphics2D canvas(BufferedImage image) {
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        return g;
    }

    static void background(Graphics2D g, int width, int height) {
        g.setPaint(new GradientPaint(0, 0, DUSK, width, height, NIGHT));
        g.fillRect(0, 0, width, height);
    }

    /** Icona quadrata con angoli arrotondati su fondo trasparente. */
    static BufferedImage icon(int size) {
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = canvas(image);
        g.setPaint(new GradientPaint(0, 0, DUSK, size, size, NIGHT));
        g.fill(new RoundRectangle2D.Double(0, 0, size, size, size * 0.36, size * 0.36));
        mark(g, size * 0.11, size * 0.11, size * 0.78);
        g.dispose();
        return image;
    }

    /** Marchio e nome affiancati, centrati, senza trasparenza. */
    static BufferedImage banner(int width, int height) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = canvas(image);
        background(g, width, height);
        lockup(g, width / 2.0, height / 2.0, width * 0.80, height * 0.46);
        g.dispose();
        return image;
    }

    /** Marchio + "FuocoAriaTv" centrati in (cx, cy), larghi al più maxWidth. */
    static void lockup(Graphics2D g, double cx, double cy, double maxWidth, double markSize) {
        FontRenderContext context = g.getFontRenderContext();
        Font font = new Font("SansSerif", Font.BOLD, 100);
        double textAt100 = font.getStringBounds("FuocoAriaTv", context).getWidth();
        double gap = markSize * 0.14;
        double fontSize = Math.min(markSize * 0.52, (maxWidth - markSize - gap) / textAt100 * 100);
        font = font.deriveFont((float) fontSize);
        Rectangle2D bounds = font.getStringBounds("FuocoAriaTv", context);
        double left = cx - (markSize + gap + bounds.getWidth()) / 2;
        mark(g, left, cy - markSize / 2, markSize);
        double x = left + markSize + gap;
        double baseline = cy + fontSize * 0.36;
        g.setFont(font);
        g.setColor(Color.WHITE);
        g.drawString("FuocoAria", (float) x, (float) baseline);
        g.setColor(GOLD);
        g.drawString("Tv", (float) (x + font.getStringBounds("FuocoAria", context).getWidth()), (float) baseline);
    }

    /** Il marchio, disegnato in un quadrato di lato size con l'angolo in (x, y). */
    static void mark(Graphics2D g, double x, double y, double size) {
        AffineTransform before = g.getTransform();
        g.translate(x, y);
        g.scale(size / 100, size / 100);
        g.translate(3, 0);

        Path2D flame = new Path2D.Double();
        flame.moveTo(64, 5);
        flame.curveTo(67, 25, 93, 34, 93, 62);
        flame.curveTo(93, 82, 78, 96, 60, 96);
        flame.curveTo(42, 96, 29, 83, 29, 66);
        flame.curveTo(29, 53, 36, 45, 43, 37);
        flame.curveTo(43, 45, 47, 50, 53, 52);
        flame.curveTo(47, 33, 50, 16, 64, 5);
        flame.closePath();
        g.setPaint(new GradientPaint(60, 96, EMBER, 66, 8, GOLD));
        g.fill(flame);

        Path2D heart = new Path2D.Double();
        heart.moveTo(62, 53);
        heart.curveTo(66, 63, 77, 68, 77, 79);
        heart.curveTo(77, 87, 70, 93, 61, 93);
        heart.curveTo(52, 93, 46, 87, 46, 79);
        heart.curveTo(46, 70, 58, 65, 62, 53);
        heart.closePath();
        g.setPaint(new GradientPaint(61, 93, GOLD, 62, 55, GLOW));
        g.fill(heart);

        g.setColor(AIR);
        g.setStroke(new BasicStroke(6.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        Path2D upper = new Path2D.Double();
        upper.moveTo(8, 52);
        upper.curveTo(13, 52, 18, 52, 22, 50);
        upper.curveTo(29, 46, 27, 37, 20, 39);
        g.draw(upper);
        Path2D middle = new Path2D.Double();
        middle.moveTo(1, 68);
        middle.lineTo(18, 68);
        g.draw(middle);
        Path2D lower = new Path2D.Double();
        lower.moveTo(9, 83);
        lower.curveTo(13, 83, 18, 83, 21, 85);
        lower.curveTo(26, 89, 23, 96, 17, 93);
        g.draw(lower);

        g.setTransform(before);
    }
}
