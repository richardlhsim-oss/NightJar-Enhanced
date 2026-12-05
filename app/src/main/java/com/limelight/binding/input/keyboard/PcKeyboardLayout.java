package com.limelight.binding.input.keyboard;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * The keys of the on-screen PC keyboard, row by row. Every layout shares the physical key positions
 * and their codes, so a press always sends what a US keyboard sends from that spot; the layout
 * changes only the legends, so the key shows what a host set to the same layout types. German adds
 * the ISO key between Shift and Y, swaps Z and Y, and gives AltGr to the right Alt key. French adds
 * the ISO key between Shift and W, swaps A and Q and Z and W, moves M beside L, and gives AltGr to
 * the right Alt key.
 */
public final class PcKeyboardLayout {
    public static final String AUTO = "auto";
    public static final String US = "us";
    public static final String DE = "de";
    public static final String FR = "fr";
    public static final String[] IDS = {US, DE, FR};

    /** Width of the main block plus the navigation block, in key units. */
    private static final float WIDTH = 18.5f;
    private static final float NAV_X = 15.5f;

    private static final PcKeyboardLayout LAYOUT_US = build(US);
    private static final PcKeyboardLayout LAYOUT_DE = build(DE);
    private static final PcKeyboardLayout LAYOUT_FR = build(FR);

    public final String id;
    private final List<List<PcKey>> rows;

    private PcKeyboardLayout(String id, List<List<PcKey>> rows) {
        this.id = id;
        this.rows = rows;
    }

    public List<List<PcKey>> rows() {
        return rows;
    }

    public int rowCount() {
        return rows.size();
    }

    public float widthUnits() {
        return WIDTH;
    }

    /** The key with the given id, or null. Ids name the US key at that position, such as "Y" or "Backquote". */
    public PcKey key(String keyId) {
        for (List<PcKey> row : rows) {
            for (PcKey key : row) {
                if (key.id.equals(keyId)) return key;
            }
        }
        return null;
    }

    public static PcKeyboardLayout byId(String id) {
        if (FR.equals(id)) return LAYOUT_FR;
        return DE.equals(id) ? LAYOUT_DE : LAYOUT_US;
    }

    /** The layout for the preference value ("auto", "us", "de" or "fr"); auto follows the system language. */
    public static PcKeyboardLayout resolve(String preference, Locale locale) {
        if (FR.equals(preference)) return LAYOUT_FR;
        if (DE.equals(preference)) return LAYOUT_DE;
        if (US.equals(preference)) return LAYOUT_US;
        if (usesGermanKeys(locale)) return LAYOUT_DE;
        return usesFrenchKeys(locale) ? LAYOUT_FR : LAYOUT_US;
    }

    /** QWERTZ is the norm in Germany, Austria, Luxembourg and Liechtenstein; Swiss and other German speakers differ. */
    private static boolean usesGermanKeys(Locale locale) {
        if (locale == null || !"de".equals(locale.getLanguage())) return false;
        String country = locale.getCountry();
        return country.isEmpty() || "DE".equals(country) || "AT".equals(country)
                || "LU".equals(country) || "LI".equals(country);
    }

    /** AZERTY is the norm in France and Monaco; Belgian, Canadian and Swiss French use other layouts. */
    private static boolean usesFrenchKeys(Locale locale) {
        if (locale == null || !"fr".equals(locale.getLanguage())) return false;
        String country = locale.getCountry();
        return country.isEmpty() || "FR".equals(country) || "MC".equals(country);
    }

    private static PcKeyboardLayout build(String id) {
        boolean de = DE.equals(id);
        boolean fr = FR.equals(id);
        String esc = fr ? "Échap" : "Esc";
        String prtSc = de ? "Druck" : fr ? "Impr. écran" : "PrtSc";
        String scrLk = de ? "Rollen" : fr ? "Défil" : "ScrLk";
        String ins = de ? "Einfg" : fr ? "Inser" : "Ins";
        String home = de ? "Pos1" : fr ? "Origine" : "Home";
        String pgUp = de ? "Bild↑" : fr ? "Page préc." : "PgUp";
        String del = de ? "Entf" : fr ? "Suppr" : "Del";
        String end = de ? "Ende" : fr ? "Fin" : "End";
        String pgDn = de ? "Bild↓" : fr ? "Page suiv." : "PgDn";
        String caps = de ? "⇪" : fr ? "Verr. maj" : "Caps";
        String ctrl = de ? "Strg" : "Ctrl";
        List<List<PcKey>> rows = new ArrayList<>();
        Row r = new Row(rows);

        // Function row.
        r.add("Esc", 0x1B, esc, 1, false);
        r.gap(1);
        for (int i = 0; i < 12; i++) {
            if (i == 4 || i == 8) r.gap(0.5f);
            r.add("F" + (i + 1), 0x70 + i, "F" + (i + 1), 1, true);
        }
        r.at(NAV_X);
        r.add("PrtSc", 0x2C, prtSc, 1, false);
        r.add("ScrLk", 0x91, scrLk, 1, false);
        r.add("Pause", 0x13, "Pause", 1, false);

        // Number row.
        r = r.next();
        if (de) {
            r.add("Backquote", 0xC0, "^", "°", null, 1);
            r.add("1", 0x31, "1", "!", null, 1);
            r.add("2", 0x32, "2", "\"", "²", 1);
            r.add("3", 0x33, "3", "§", "³", 1);
            r.add("4", 0x34, "4", "$", null, 1);
            r.add("5", 0x35, "5", "%", null, 1);
            r.add("6", 0x36, "6", "&", null, 1);
            r.add("7", 0x37, "7", "/", "{", 1);
            r.add("8", 0x38, "8", "(", "[", 1);
            r.add("9", 0x39, "9", ")", "]", 1);
            r.add("0", 0x30, "0", "=", "}", 1);
            r.add("Minus", 0xBD, "ß", "?", "\\", 1);
            r.add("Equal", 0xBB, "´", "`", null, 1);
        } else if (fr) {
            r.add("Backquote", 0xC0, "²", null, null, 1);
            r.add("1", 0x31, "&", "1", null, 1);
            r.add("2", 0x32, "é", "2", "~", 1);
            r.add("3", 0x33, "\"", "3", "#", 1);
            r.add("4", 0x34, "'", "4", "{", 1);
            r.add("5", 0x35, "(", "5", "[", 1);
            r.add("6", 0x36, "-", "6", "|", 1);
            r.add("7", 0x37, "è", "7", "`", 1);
            r.add("8", 0x38, "_", "8", "\\", 1);
            r.add("9", 0x39, "ç", "9", "^", 1);
            r.add("0", 0x30, "à", "0", "@", 1);
            r.add("Minus", 0xBD, ")", "°", "]", 1);
            r.add("Equal", 0xBB, "=", "+", "}", 1);
        } else {
            r.add("Backquote", 0xC0, "`", "~", null, 1);
            String shifted = "!@#$%^&*()";
            for (int i = 1; i <= 10; i++) {
                String digit = String.valueOf(i % 10);
                r.add(digit, 0x30 + i % 10, digit, String.valueOf(shifted.charAt(i - 1)), null, 1);
            }
            r.add("Minus", 0xBD, "-", "_", null, 1);
            r.add("Equal", 0xBB, "=", "+", null, 1);
        }
        r.add("Backspace", 0x08, "⌫", 2, true);
        r.at(NAV_X);
        r.add("Ins", 0x2D, ins, 1, true);
        r.add("Home", 0x24, home, 1, true);
        r.add("PgUp", 0x21, pgUp, 1, true);

        // Top letter row.
        r = r.next();
        r.add("Tab", 0x09, "Tab", 1.5f, true);
        String top = "QWERTYUIOP";
        String topFr = "AZERTYUIOP";
        for (int i = 0; i < top.length(); i++) {
            char c = top.charAt(i);
            // German swaps Z and Y; the key at the US Q position carries the French A.
            String legend = de ? (c == 'Y' ? "Z" : String.valueOf(c))
                    : fr ? String.valueOf(topFr.charAt(i)) : String.valueOf(c);
            String altGr = de ? (c == 'Q' ? "@" : c == 'E' ? "€" : null)
                    : fr && c == 'E' ? "€" : null;
            r.add(String.valueOf(c), c, legend, null, altGr, 1);
        }
        if (de) {
            r.add("BracketLeft", 0xDB, "Ü", null, null, 1);
            r.add("BracketRight", 0xDD, "+", "*", "~", 1);
            r.add("Enter", 0x0D, "↵", 1.5f, true);
        } else if (fr) {
            r.add("BracketLeft", 0xDB, "^", "¨", null, 1);
            r.add("BracketRight", 0xDD, "$", "£", "¤", 1);
            r.add("Enter", 0x0D, "↵", 1.5f, true);
        } else {
            r.add("BracketLeft", 0xDB, "[", "{", null, 1);
            r.add("BracketRight", 0xDD, "]", "}", null, 1);
            r.add("Backslash", 0xDC, "\\", "|", null, 1.5f);
        }
        r.at(NAV_X);
        r.add("Del", 0x2E, del, 1, true);
        r.add("End", 0x23, end, 1, true);
        r.add("PgDn", 0x22, pgDn, 1, true);

        // Home row.
        r = r.next();
        r.add("Caps", 0x14, caps, de || fr ? 2.25f : 1.75f, false);
        String homeRow = "ASDFGHJKL";
        String homeRowFr = "QSDFGHJKL";
        for (int i = 0; i < homeRow.length(); i++) {
            char c = homeRow.charAt(i);
            r.add(String.valueOf(c), c, fr ? String.valueOf(homeRowFr.charAt(i)) : String.valueOf(c), null, null, 1);
        }
        if (de) {
            r.add("Semicolon", 0xBA, "Ö", null, null, 1);
            r.add("Quote", 0xDE, "Ä", null, null, 1);
            r.add("Backslash", 0xDC, "#", "'", null, 1.75f);
        } else if (fr) {
            r.add("Semicolon", 0xBA, "M", null, null, 1);
            r.add("Quote", 0xDE, "ù", "%", null, 1);
            r.add("Backslash", 0xDC, "*", "µ", null, 1.75f);
        } else {
            r.add("Semicolon", 0xBA, ";", ":", null, 1);
            r.add("Quote", 0xDE, "'", "\"", null, 1);
            r.add("Enter", 0x0D, "↵", 2.25f, true);
        }

        // Bottom letter row.
        r = r.next();
        r.modifier("ShiftL", PcModifier.SHIFT, de ? "⇧" : fr ? "Maj" : "Shift", de || fr ? 1.25f : 2.25f);
        if (de) r.add("IntlBackslash", 0xE2, "<", ">", "|", 1);
        else if (fr) r.add("IntlBackslash", 0xE2, "<", ">", null, 1);
        if (fr) {
            String bottomFr = "WXCVBN";
            String idsFr = "ZXCVBN";
            for (int i = 0; i < bottomFr.length(); i++) {
                char idChar = idsFr.charAt(i);
                r.add(String.valueOf(idChar), idChar, String.valueOf(bottomFr.charAt(i)), null, null, 1);
            }
            // M moved beside L, so its US position carries the comma and the rest shift along.
            r.add("M", 0x4D, ",", "?", null, 1);
            r.add("Comma", 0xBC, ";", ".", null, 1);
            r.add("Period", 0xBE, ":", "/", null, 1);
            r.add("Slash", 0xBF, "!", "§", null, 1);
        } else {
            String bottom = "ZXCVBNM";
            for (int i = 0; i < bottom.length(); i++) {
                char c = bottom.charAt(i);
                char legend = de && c == 'Z' ? 'Y' : c;
                r.add(String.valueOf(c), c, String.valueOf(legend), null, de && c == 'M' ? "µ" : null, 1);
            }
            if (de) {
                r.add("Comma", 0xBC, ",", ";", null, 1);
                r.add("Period", 0xBE, ".", ":", null, 1);
                r.add("Slash", 0xBF, "-", "_", null, 1);
            } else {
                r.add("Comma", 0xBC, ",", "<", null, 1);
                r.add("Period", 0xBE, ".", ">", null, 1);
                r.add("Slash", 0xBF, "/", "?", null, 1);
            }
        }
        r.modifier("ShiftR", PcModifier.SHIFT, de ? "⇧" : fr ? "Maj" : "Shift", 2.75f);
        r.at(NAV_X + 1);
        r.add("Up", 0x26, "↑", 1, true);

        // Space row.
        r = r.next();
        r.modifier("CtrlL", PcModifier.CTRL, ctrl, 1.25f);
        r.modifier("WinL", PcModifier.WIN, "Win", 1.25f);
        r.modifier("AltL", PcModifier.ALT, "Alt", 1.25f);
        r.add("Space", 0x20, " ", 6.25f, true);
        if (de || fr) r.modifier("AltGr", PcModifier.ALTGR, "AltGr", 1.25f);
        else r.modifier("AltR", PcModifier.ALT, "Alt", 1.25f);
        r.modifier("WinR", PcModifier.WIN, "Win", 1.25f);
        r.add("Menu", 0x5D, "Menu", 1.25f, false);
        r.modifier("CtrlR", PcModifier.CTRL, ctrl, 1.25f);
        r.at(NAV_X);
        r.add("Left", 0x25, "←", 1, true);
        r.add("Down", 0x28, "↓", 1, true);
        r.add("Right", 0x27, "→", 1, true);

        List<List<PcKey>> frozen = new ArrayList<>();
        for (List<PcKey> row : rows) frozen.add(Collections.unmodifiableList(row));
        return new PcKeyboardLayout(id, Collections.unmodifiableList(frozen));
    }

    /** Appends keys left to right to the current row. */
    private static final class Row {
        private final List<List<PcKey>> rows;
        private final List<PcKey> keys = new ArrayList<>();
        private float cursor;

        Row(List<List<PcKey>> rows) {
            this.rows = rows;
            rows.add(keys);
        }

        Row next() {
            return new Row(rows);
        }

        void gap(float width) {
            cursor += width;
        }

        void at(float x) {
            cursor = x;
        }

        void add(String id, int vk, String label, float width, boolean repeats) {
            keys.add(new PcKey(id, vk, label, null, null, null, cursor, width, repeats));
            cursor += width;
        }

        void add(String id, int vk, String label, String shiftLabel, String altGrLabel, float width) {
            keys.add(new PcKey(id, vk, label, shiftLabel, altGrLabel, null, cursor, width, true));
            cursor += width;
        }

        void modifier(String id, PcModifier modifier, String label, float width) {
            keys.add(new PcKey(id, modifier.vk, label, null, null, modifier, cursor, width, false));
            cursor += width;
        }
    }
}
