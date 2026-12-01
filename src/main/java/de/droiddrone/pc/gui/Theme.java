package de.droiddrone.pc.gui;

import com.formdev.flatlaf.FlatDarkLaf;
import com.formdev.flatlaf.FlatLaf;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.UIManager;
import javax.swing.border.AbstractBorder;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Insets;
import java.awt.LayoutManager;
import java.awt.RenderingHints;
import java.awt.font.TextAttribute;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Military look: black base, signal red accents, yellow for warnings, green for "OK", square corners, red corner
 * brackets on panels, Barlow lettering (condensed for headings) and JetBrains Mono readouts.
 */
final class Theme {
    static final Color BG = new Color(0x000000);
    static final Color PANEL = new Color(0x0a0a0a);
    static final Color PANEL_2 = new Color(0x161616);
    static final Color LINE = new Color(0x2e2e2a);
    static final Color TEXT = new Color(0xe6e6e0);
    static final Color MUTED = new Color(0x8c8c7e);
    static final Color ACCENT = new Color(0xe31b23); // signal red
    static final Color OK = new Color(0x009639);
    static final Color WARN = new Color(0xfcd405);
    static final Color BAD = new Color(0xff5a4e);  // lighter than the accent, so errors stand out
    /** For HTML text. */
    static final String MUTED_HEX = "#8c8c7e";
    static final String TEXT_HEX = "#e6e6e0";
    static final String OK_HEX = "#2ec45a";
    static final String WARN_HEX = "#fcd405";
    static final String BAD_HEX = "#ff5a4e";
    static final String ACCENT_HEX = "#e31b23";

    /**
     * The app's own lettering (2026-11-24, the pilot: away from the standard fonts): Barlow Medium for text (Barlow Bold
     * where bold), Barlow Semi Condensed Bold for headings, JetBrains Mono for figures - SIL OFL 1.1, in resources/fonts/
     * with their licences. Registered here, before the family list is read, so new Font(family, BOLD, ..) finds the real
     * bold faces (no smeared synthetic bold). A file that can't be read leaves the fonts the app had before.
     * <p>
     * The same day, the pilot: "a lot of the text is very hard to read" - Barlow Regular was thin on the dark panels and
     * Barlow Condensed's small headings (8 - 11 pt) cramped: text went to Medium, headings to Semi Condensed (still
     * narrower than the Bahnschrift the layouts were made for).
     */
    private static final String[] FONT_FILES = {"Barlow-Regular.ttf", "Barlow-Medium.ttf", "Barlow-Bold.ttf",
            "BarlowSemiCondensed-Bold.ttf", "JetBrainsMono-Regular.ttf", "JetBrainsMono-Bold.ttf"};
    private static final int FONTS_REGISTERED = registerFonts();
    private static final List<String> FONTS = Arrays.asList(
            GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames());
    /** Plain text: Barlow Medium (its own family name in the font file); bold text: Barlow's Bold face. */
    private static final String TEXT_FONT = first("Barlow Medium", "Barlow", "Bahnschrift", "Segoe UI");
    private static final String TEXT_BOLD_FONT = FONTS.contains("Barlow") ? "Barlow" : TEXT_FONT;
    // Java sees no "Bahnschrift SemiBold Condensed" family, so the headings up to 1.0.72 were Bahnschrift Bold
    private static final String HEADING_FONT = first("Barlow Semi Condensed", "Bahnschrift", "Segoe UI");
    private static final String MONO_FONT = first("JetBrains Mono", "Consolas", "Cascadia Mono", Font.MONOSPACED);
    /*
     * Each new face is set to the capital height of the font it replaced, so a size asked for looks as big as before
     * (capitals in 1/1000 of the size: Bahnschrift 710, Bahnschrift Bold 741, Consolas Bold 638; Barlow and Barlow
     * Condensed 700, JetBrains Mono 730). Barlow's text needs nothing (and is 5-8 % narrower).
     */
    /**
     * JetBrains Mono at the same size came out 9 % wider and its line 32 % taller (ascent 1020 + descent 300, room
     * for accents): the OSD's readouts, 24 px apart at 720p, overlapped (FleetOsdTest). At Consolas' capital height it
     * is 5 % narrower than Consolas and fits those rows.
     */
    static final float MONO_SCALE = "JetBrains Mono".equals(MONO_FONT) ? 638f / 730f : 1f;
    /** Barlow Semi Condensed at the same size looked a size smaller (capitals 700 against 741); so set, it is still narrower. */
    static final float HEADING_SCALE = HEADING_FONT.startsWith("Barlow") ? 741f / 700f : 1f;

    private Theme() {
    }

    /** Registers the bundled fonts; how many were (0: the system's fonts stand in). */
    private static int registerFonts() {
        GraphicsEnvironment ge = GraphicsEnvironment.getLocalGraphicsEnvironment();
        int n = 0;
        for (String file : FONT_FILES) {
            try (java.io.InputStream in = Theme.class.getResourceAsStream("/fonts/" + file)) {
                if (in == null) throw new java.io.FileNotFoundException("not in the app");
                ge.registerFont(Font.createFont(Font.TRUETYPE_FONT, new java.io.BufferedInputStream(in)));
                n++; // false from registerFont: the same font is installed already - that one is used
            } catch (Exception e) {
                System.err.println("Font " + file + " not loaded (" + e.getMessage() + "): the system's font is used");
            }
        }
        return n;
    }

    private static String first(String... names) {
        for (String n : names) if (FONTS.contains(n)) return n;
        return names[names.length - 1];
    }

    static void install() {
        FlatLaf.setGlobalExtraDefaults(Map.of(
                "@accentColor", "#e31b23",
                "@background", "#000000",
                "@foreground", "#e6e6e0",
                "@selectionBackground", "#e31b23",
                "@selectionForeground", "#ffffff"));
        FlatDarkLaf.setup();
        for (String key : new String[]{"Button.arc", "Component.arc", "TextComponent.arc", "CheckBox.arc", "ProgressBar.arc"}) {
            UIManager.put(key, 0);
        }
        UIManager.put("ScrollBar.width", 8);
        UIManager.put("ScrollBar.thumb", LINE);
        UIManager.put("Component.focusColor", ACCENT);
        UIManager.put("Component.focusedBorderColor", ACCENT);
        UIManager.put("TextField.background", PANEL_2);
        UIManager.put("ComboBox.background", PANEL_2);
        UIManager.put("ToolTip.background", PANEL_2);
        UIManager.put("defaultFont", font(Font.PLAIN, 13f));
        UIManager.put("FileChooser.shortcuts.buttonSize", new java.awt.Dimension(108, 64)); // "Recent Items" read "Recent Ite..." at 84
        ScaleSafeUI.install(); // no "..." on labels and buttons at 125-200 % display scaling
    }

    static Font font(int style, float size) {
        // bold from Barlow's own Bold face; plain and italic from Medium (italic slanted: no Barlow italic bundled)
        return cached(0, style, size, () -> (style & Font.BOLD) != 0 ? new Font(TEXT_BOLD_FONT, style, 12).deriveFont(size)
                : new Font(TEXT_FONT, style, 12).deriveFont(size));
    }

    /** Uppercase, condensed, widely spaced - stencil-like headings. */
    static Font headingFont(float size) {
        return cached(1, Font.BOLD, size, () -> new Font(HEADING_FONT, Font.BOLD, 12).deriveFont(size * HEADING_SCALE).deriveFont(Map.of(TextAttribute.TRACKING, 0.08f)));
    }

    static Font monoFont(int style, float size) {
        return cached(2, style, size, () -> new Font(MONO_FONT, style, 12).deriveFont(size * MONO_SCALE));
    }

    /**
     * The fonts made so far, by family, style and size (1.0.49): the OSD asked for about 30 new ones every paint, 30+
     * times a second, and the map for its own. Fonts never change once made. The newest FONT_CACHE kept (a window
     * being resized makes a new OSD size at every step).
     */
    static final int FONT_CACHE = 256;
    private static final Map<Long, Font> FONTS_MADE = new java.util.LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, Font> eldest) {
            return size() > FONT_CACHE;
        }
    };

    private static Font cached(int family, int style, float size, java.util.function.Supplier<Font> make) {
        long key = ((long) family << 40) | ((long) (style & 0xff) << 32) | (Float.floatToIntBits(size) & 0xffffffffL);
        synchronized (FONTS_MADE) {
            Font f = FONTS_MADE.get(key);
            if (f == null) {
                f = make.get();
                FONTS_MADE.put(key, f);
            }
            return f;
        }
    }

    static JLabel label(String text, Font font, Color color) {
        JLabel label = new JLabel(text);
        label.setFont(font);
        label.setForeground(color);
        return label;
    }

    /** "LINK" style section marker (red heading). */
    static JLabel sectionTitle(String text) {
        return label(text.toUpperCase(), headingFont(12.5f), ACCENT);
    }

    static JPanel card(LayoutManager layout) {
        JPanel panel = new JPanel(layout);
        panel.setBackground(PANEL);
        panel.setBorder(BorderFactory.createCompoundBorder(new BracketBorder(), BorderFactory.createEmptyBorder(14, 16, 14, 16)));
        return panel;
    }

    static JButton primaryButton(String text) {
        JButton button = new TacticalButton(text.toUpperCase(), true);
        button.setFont(headingFont(14.5f));
        button.setBackground(ACCENT);
        button.setForeground(BG); // black on the red
        button.setFocusPainted(false);
        button.setBorder(BorderFactory.createEmptyBorder(9, 22, 9, 22));
        return button;
    }

    static JButton secondaryButton(String text) {
        JButton button = new TacticalButton(text.toUpperCase(), false);
        button.setFont(headingFont(13.5f));
        button.setBackground(BG);
        button.setForeground(ACCENT);
        button.setFocusPainted(false);
        button.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(ACCENT, 1),
                BorderFactory.createEmptyBorder(7, 16, 7, 16)));
        return button;
    }

    /**
     * I-006: secondary buttons that look off while they are - a grey frame and grey words (off, they kept their red
     * frame and red words: PREVIOUS FLIGHTS with no flight looked ready to PLAY, REPORT, EXPORT and DELETE).
     */
    static void greyWhenOff(JButton... buttons) {
        for (JButton b : buttons) {
            Color on = b.getForeground();
            java.beans.PropertyChangeListener look = e -> {
                boolean enabled = b.isEnabled();
                b.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(enabled ? ACCENT : LINE, 1),
                        BorderFactory.createEmptyBorder(7, 16, 7, 16)));
                b.setForeground(enabled ? on : MUTED);
            };
            b.addPropertyChangeListener("enabled", look);
            look.propertyChange(null);
        }
    }

    static void transparent(JComponent... components) {
        for (JComponent c : components) c.setOpaque(false);
    }

    static Graphics2D smooth(Graphics2D g) {
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        return g;
    }

    static Color alpha(Color c, int alpha) {
        return new Color(c.getRed(), c.getGreen(), c.getBlue(), alpha);
    }

    /** Thin frame with red L-shaped corner brackets, like a targeting reticle. */
    static final class BracketBorder extends AbstractBorder {
        private static final int ARM = 12;

        @Override
        public void paintBorder(Component c, Graphics graphics, int x, int y, int w, int h) {
            Graphics2D g = (Graphics2D) graphics.create();
            g.setColor(LINE);
            g.drawRect(x, y, w - 1, h - 1);
            g.setColor(ACCENT);
            g.setStroke(new BasicStroke(2f));
            int r = x + w - 1;
            int b = y + h - 1;
            g.drawLine(x, y, x + ARM, y);
            g.drawLine(x, y, x, y + ARM);
            g.drawLine(r, y, r - ARM, y);
            g.drawLine(r, y, r, y + ARM);
            g.drawLine(x, b, x + ARM, b);
            g.drawLine(x, b, x, b - ARM);
            g.drawLine(r, b, r - ARM, b);
            g.drawLine(r, b, r, b - ARM);
            g.dispose();
        }

        @Override
        public Insets getBorderInsets(Component c) {
            return new Insets(2, 2, 2, 2);
        }
    }
}
