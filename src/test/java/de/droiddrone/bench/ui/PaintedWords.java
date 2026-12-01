package de.droiddrone.bench.ui;

import de.droiddrone.bench.Ui;

import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Component;
import java.awt.Composite;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsConfiguration;
import java.awt.Image;
import java.awt.Paint;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.Stroke;
import java.awt.font.FontRenderContext;
import java.awt.font.GlyphVector;
import java.awt.geom.AffineTransform;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.awt.image.BufferedImageOp;
import java.awt.image.ImageObserver;
import java.awt.image.RenderedImage;
import java.awt.image.renderable.RenderableImage;
import java.text.AttributedCharacterIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 2026-11-30 baseline: what a component paints, read as a pilot reads it - the words it draws (the OSD, the map's tags)
 * with their colour, how see-through and how big, and the lines it strokes (a flight path's legs, the OSD's red frame).
 * The component is painted once into a picture through a {@link Graphics2D} that hands every call on and notes the
 * words and strokes: the app's own painting, nothing made up. The OSD's outline (each word drawn eight times in black
 * under itself) is left out: only a word's own colour counts. Swing thread inside; call from the scene's.
 */
final class PaintedWords {
    /** A word as painted: its colour (alpha in it as drawn), the composite's alpha, where (device pixels) and its scale. */
    record Word(String text, Color colour, float alpha, double x, double y, double scale) {
        boolean is(Color c) {
            return colour.getRGB() == c.getRGB() || (colour.getRed() == c.getRed() && colour.getGreen() == c.getGreen() && colour.getBlue() == c.getBlue());
        }
    }

    /** A line or shape stroked (width -1: a dot filled): its colour and alpha, its bounds (device pixels). */
    record Stroked(Color colour, float alpha, Rectangle bounds, float width) {
    }

    /** One paint of a component: the picture, its words and strokes. */
    record Painted(BufferedImage picture, List<Word> words, List<Stroked> strokes) {
        /** The words in their own (non-outline) colour, as one list of texts. */
        List<String> texts() {
            List<String> out = new ArrayList<>();
            for (Word w : words) out.add(w.text());
            return out;
        }

        /** The first word that holds this part; null: none. */
        Word find(String part) {
            for (Word w : words) if (w.text().contains(part)) return w;
            return null;
        }

        boolean has(String part) {
            return find(part) != null;
        }

        /** The words that start so. */
        List<Word> startingWith(String start) {
            List<Word> out = new ArrayList<>();
            for (Word w : words) if (w.text().startsWith(start)) out.add(w);
            return out;
        }
    }

    private PaintedWords() {
    }

    /** The OSD's outline colour (OsdRenderer.OUTLINE): words in it are the eight shadows, not the word. */
    private static boolean outline(Color c) {
        return c.getRed() == 0 && c.getGreen() == 0 && c.getBlue() == 0 && c.getAlpha() == 200;
    }

    /** The component painted once, as it is now. */
    static Painted of(Component c) {
        return Ui.edt(() -> {
            int w = Math.max(1, c.getWidth()), h = Math.max(1, c.getHeight());
            BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            Graphics2D real = img.createGraphics();
            Sink sink = new Sink();
            Recorder r = new Recorder(real, sink);
            try {
                c.paint(r);
            } finally {
                r.dispose();
            }
            return new Painted(img, List.copyOf(sink.words), List.copyOf(sink.strokes));
        });
    }

    private static final class Sink {
        final List<Word> words = new ArrayList<>();
        final List<Stroked> strokes = new ArrayList<>();
    }

    /** Every call handed on to d; drawString, drawGlyphVector and draw noted first. */
    private static final class Recorder extends Graphics2D {
        private final Graphics2D d;
        private final Sink sink;

        Recorder(Graphics2D d, Sink sink) {
            this.d = d;
            this.sink = sink;
        }

        private float alpha() {
            Composite c = d.getComposite();
            return c instanceof AlphaComposite a ? a.getAlpha() : 1f;
        }

        private Color colour() {
            Paint p = d.getPaint();
            return p instanceof Color c ? c : d.getColor();
        }

        private void word(String s, double x, double y) {
            if (s == null || s.isBlank()) return;
            Color c = colour();
            if (outline(c)) return;
            AffineTransform t = d.getTransform();
            Point2D at = t.transform(new Point2D.Double(x, y), null);
            double scale = Math.sqrt(Math.abs(t.getDeterminant()));
            sink.words.add(new Word(s, c, alpha(), at.getX(), at.getY(), scale));
        }

        private void stroke(Shape s) {
            Color c = colour();
            Rectangle b = d.getTransform().createTransformedShape(s).getBounds();
            Stroke st = d.getStroke();
            float width = st instanceof java.awt.BasicStroke bs ? bs.getLineWidth() : 1f;
            sink.strokes.add(new Stroked(c, alpha() * c.getAlpha() / 255f, b, width));
        }

        // ---- the noted calls

        @Override
        public void drawString(String str, int x, int y) {
            word(str, x, y);
            d.drawString(str, x, y);
        }

        @Override
        public void drawString(String str, float x, float y) {
            word(str, x, y);
            d.drawString(str, x, y);
        }

        @Override
        public void drawString(AttributedCharacterIterator it, int x, int y) {
            word(text(it), x, y);
            d.drawString(it, x, y);
        }

        @Override
        public void drawString(AttributedCharacterIterator it, float x, float y) {
            word(text(it), x, y);
            d.drawString(it, x, y);
        }

        private static String text(AttributedCharacterIterator it) {
            StringBuilder s = new StringBuilder();
            for (char ch = it.first(); ch != AttributedCharacterIterator.DONE; ch = it.next()) s.append(ch);
            it.first();
            return s.toString();
        }

        @Override
        public void drawGlyphVector(GlyphVector g, float x, float y) {
            d.drawGlyphVector(g, x, y);
        }

        @Override
        public void draw(Shape s) {
            stroke(s);
            d.draw(s);
        }

        @Override
        public void drawLine(int x1, int y1, int x2, int y2) {
            stroke(new java.awt.geom.Line2D.Float(x1, y1, x2, y2));
            d.drawLine(x1, y1, x2, y2);
        }

        @Override
        public void drawRect(int x, int y, int width, int height) {
            stroke(new Rectangle(x, y, width, height));
            d.drawRect(x, y, width, height);
        }

        // ---- handed on

        @Override
        public Graphics create() {
            return new Recorder((Graphics2D) d.create(), sink);
        }

        @Override
        public void dispose() {
            d.dispose();
        }

        @Override
        public void drawImage(BufferedImage img, BufferedImageOp op, int x, int y) {
            d.drawImage(img, op, x, y);
        }

        @Override
        public boolean drawImage(Image img, AffineTransform xform, ImageObserver obs) {
            return d.drawImage(img, xform, obs);
        }

        @Override
        public void drawRenderedImage(RenderedImage img, AffineTransform xform) {
            d.drawRenderedImage(img, xform);
        }

        @Override
        public void drawRenderableImage(RenderableImage img, AffineTransform xform) {
            d.drawRenderableImage(img, xform);
        }

        @Override
        public void fill(Shape s) {
            if (s instanceof java.awt.geom.Ellipse2D) { // a dot (REC's): noted with width -1
                Color c = colour();
                sink.strokes.add(new Stroked(c, alpha() * c.getAlpha() / 255f, d.getTransform().createTransformedShape(s).getBounds(), -1f));
            }
            d.fill(s);
        }

        @Override
        public boolean hit(Rectangle rect, Shape s, boolean onStroke) {
            return d.hit(rect, s, onStroke);
        }

        @Override
        public GraphicsConfiguration getDeviceConfiguration() {
            return d.getDeviceConfiguration();
        }

        @Override
        public void setComposite(Composite comp) {
            d.setComposite(comp);
        }

        @Override
        public void setPaint(Paint paint) {
            d.setPaint(paint);
        }

        @Override
        public void setStroke(Stroke s) {
            d.setStroke(s);
        }

        @Override
        public void setRenderingHint(RenderingHints.Key hintKey, Object hintValue) {
            d.setRenderingHint(hintKey, hintValue);
        }

        @Override
        public Object getRenderingHint(RenderingHints.Key hintKey) {
            return d.getRenderingHint(hintKey);
        }

        @Override
        public void setRenderingHints(Map<?, ?> hints) {
            d.setRenderingHints(hints);
        }

        @Override
        public void addRenderingHints(Map<?, ?> hints) {
            d.addRenderingHints(hints);
        }

        @Override
        public RenderingHints getRenderingHints() {
            return d.getRenderingHints();
        }

        @Override
        public void translate(int x, int y) {
            d.translate(x, y);
        }

        @Override
        public void translate(double tx, double ty) {
            d.translate(tx, ty);
        }

        @Override
        public void rotate(double theta) {
            d.rotate(theta);
        }

        @Override
        public void rotate(double theta, double x, double y) {
            d.rotate(theta, x, y);
        }

        @Override
        public void scale(double sx, double sy) {
            d.scale(sx, sy);
        }

        @Override
        public void shear(double shx, double shy) {
            d.shear(shx, shy);
        }

        @Override
        public void transform(AffineTransform tx) {
            d.transform(tx);
        }

        @Override
        public void setTransform(AffineTransform tx) {
            d.setTransform(tx);
        }

        @Override
        public AffineTransform getTransform() {
            return d.getTransform();
        }

        @Override
        public Paint getPaint() {
            return d.getPaint();
        }

        @Override
        public Composite getComposite() {
            return d.getComposite();
        }

        @Override
        public void setBackground(Color color) {
            d.setBackground(color);
        }

        @Override
        public Color getBackground() {
            return d.getBackground();
        }

        @Override
        public Stroke getStroke() {
            return d.getStroke();
        }

        @Override
        public void clip(Shape s) {
            d.clip(s);
        }

        @Override
        public FontRenderContext getFontRenderContext() {
            return d.getFontRenderContext();
        }

        @Override
        public Color getColor() {
            return d.getColor();
        }

        @Override
        public void setColor(Color c) {
            d.setColor(c);
        }

        @Override
        public void setPaintMode() {
            d.setPaintMode();
        }

        @Override
        public void setXORMode(Color c1) {
            d.setXORMode(c1);
        }

        @Override
        public Font getFont() {
            return d.getFont();
        }

        @Override
        public void setFont(Font font) {
            d.setFont(font);
        }

        @Override
        public FontMetrics getFontMetrics(Font f) {
            return d.getFontMetrics(f);
        }

        @Override
        public Rectangle getClipBounds() {
            return d.getClipBounds();
        }

        @Override
        public void clipRect(int x, int y, int width, int height) {
            d.clipRect(x, y, width, height);
        }

        @Override
        public void setClip(int x, int y, int width, int height) {
            d.setClip(x, y, width, height);
        }

        @Override
        public Shape getClip() {
            return d.getClip();
        }

        @Override
        public void setClip(Shape clip) {
            d.setClip(clip);
        }

        @Override
        public void copyArea(int x, int y, int width, int height, int dx, int dy) {
            d.copyArea(x, y, width, height, dx, dy);
        }

        @Override
        public void fillRect(int x, int y, int width, int height) {
            d.fillRect(x, y, width, height);
        }

        @Override
        public void clearRect(int x, int y, int width, int height) {
            d.clearRect(x, y, width, height);
        }

        @Override
        public void drawRoundRect(int x, int y, int width, int height, int arcWidth, int arcHeight) {
            d.drawRoundRect(x, y, width, height, arcWidth, arcHeight);
        }

        @Override
        public void fillRoundRect(int x, int y, int width, int height, int arcWidth, int arcHeight) {
            d.fillRoundRect(x, y, width, height, arcWidth, arcHeight);
        }

        @Override
        public void drawOval(int x, int y, int width, int height) {
            d.drawOval(x, y, width, height);
        }

        @Override
        public void fillOval(int x, int y, int width, int height) {
            d.fillOval(x, y, width, height);
        }

        @Override
        public void drawArc(int x, int y, int width, int height, int startAngle, int arcAngle) {
            d.drawArc(x, y, width, height, startAngle, arcAngle);
        }

        @Override
        public void fillArc(int x, int y, int width, int height, int startAngle, int arcAngle) {
            d.fillArc(x, y, width, height, startAngle, arcAngle);
        }

        @Override
        public void drawPolyline(int[] xPoints, int[] yPoints, int nPoints) {
            d.drawPolyline(xPoints, yPoints, nPoints);
        }

        @Override
        public void drawPolygon(int[] xPoints, int[] yPoints, int nPoints) {
            d.drawPolygon(xPoints, yPoints, nPoints);
        }

        @Override
        public void fillPolygon(int[] xPoints, int[] yPoints, int nPoints) {
            d.fillPolygon(xPoints, yPoints, nPoints);
        }

        @Override
        public boolean drawImage(Image img, int x, int y, ImageObserver observer) {
            return d.drawImage(img, x, y, observer);
        }

        @Override
        public boolean drawImage(Image img, int x, int y, int width, int height, ImageObserver observer) {
            return d.drawImage(img, x, y, width, height, observer);
        }

        @Override
        public boolean drawImage(Image img, int x, int y, Color bgcolor, ImageObserver observer) {
            return d.drawImage(img, x, y, bgcolor, observer);
        }

        @Override
        public boolean drawImage(Image img, int x, int y, int width, int height, Color bgcolor, ImageObserver observer) {
            return d.drawImage(img, x, y, width, height, bgcolor, observer);
        }

        @Override
        public boolean drawImage(Image img, int dx1, int dy1, int dx2, int dy2, int sx1, int sy1, int sx2, int sy2, ImageObserver observer) {
            return d.drawImage(img, dx1, dy1, dx2, dy2, sx1, sy1, sx2, sy2, observer);
        }

        @Override
        public boolean drawImage(Image img, int dx1, int dy1, int dx2, int dy2, int sx1, int sy1, int sx2, int sy2, Color bgcolor,
                                 ImageObserver observer) {
            return d.drawImage(img, dx1, dy1, dx2, dy2, sx1, sy1, sx2, sy2, bgcolor, observer);
        }
    }
}
