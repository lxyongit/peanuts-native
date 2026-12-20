package dev.peanuts.ui;

import android.content.Context;
import android.os.LocaleList;
import android.text.Spanned;
import android.widget.TextView;

import dev.nxnative.android.R;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** Localized display strings. English labels also identify rows, controller actions and settings. */
public final class UiText {
    private UiText() {}

    private static LocaleList locales;
    private static Map<String, String> labels;

    private static synchronized Map<String, String> catalog(Context c) {
        LocaleList current = c.getResources().getConfiguration().getLocales();
        if (current.equals(locales)) return labels;
        Map<String, String> entries = new HashMap<>();
        try (BufferedReader in = new BufferedReader(new InputStreamReader(
                c.getResources().openRawResource(R.raw.interface_labels), StandardCharsets.UTF_8))) {
            for (String line; (line = in.readLine()) != null;) {
                int sep = line.indexOf('\t');
                if (sep > 0) entries.put(line.substring(0, sep), line.substring(sep + 1));
            }
        } catch (IOException e) {
            android.util.Log.w("UiText", "Could not read interface labels", e);
        }
        locales = current;
        labels = entries;
        return entries;
    }

    public static String label(Context c, String s) {
        if (s == null || s.length() < 2) return s;
        Map<String, String> table = catalog(c);
        if (table.isEmpty()) return s;
        String translated = table.get(s);
        if (translated != null) return translated;
        // Status markers, titles with a game name and labels followed by a value.
        if (s.startsWith("Default (Settings: ") && s.endsWith(")"))
            return label(c, "Default") + " (" + label(c, "Settings") + ": " + label(c, s.substring("Default (Settings: ".length(), s.length() - 1)) + ")";
        if (s.startsWith("Default (this game's: ") && s.endsWith(")"))
            return label(c, "Game default") + " (" + s.substring("Default (this game's: ".length());
        if (s.startsWith("Between ") && s.endsWith(" and 100% of the window"))
            return format(c, "%1$s to 100%% of the window", s.substring(8, s.length() - " and 100% of the window".length()));
        if (s.startsWith("Queued, ")) return label(c, "Queued") + " · " + s.substring(8).replace(" of ", "/");
        if (s.endsWith(", for every game")) return label(c, s.substring(0, s.lastIndexOf(','))) + " · " + label(c, "All games");
        if (s.startsWith("●  ")) return "●  " + label(c, s.substring(3));
        if (s.endsWith(" set") && Character.isDigit(s.charAt(0)) && s.indexOf(' ') == s.length() - 4) {
            return format(c, "Configured options: %1$s", s.substring(0, s.length() - 4));
        }
        int space = s.lastIndexOf(' ');
        if (space > 0 && space + 1 < s.length() && Character.isDigit(s.charAt(space + 1))) {
            translated = table.get(s.substring(0, space));
            if (translated != null) return translated + s.substring(space);
        }
        if (s.endsWith("…") || s.endsWith(":")) {
            translated = table.get(s.substring(0, s.length() - 1));
            if (translated != null) return translated + s.charAt(s.length() - 1);
        }
        for (String sep : SEPARATORS) {
            int at = s.indexOf(sep);
            if (at <= 0) continue;
            translated = table.get(s.substring(0, at));
            if (translated != null) {
                String rest = s.substring(at + sep.length());
                if (" (".equals(sep) && rest.endsWith(")")) {
                    String value = rest.substring(0, rest.length() - 1);
                    return translated + sep + table.getOrDefault(value, value) + ")";
                }
                if (" · ".equals(sep) && !s.startsWith("Phone's language")) return translated + sep + rest;
                return translated + sep + table.getOrDefault(rest, rest);
            }
        }
        return s;
    }

    private static final String[] SEPARATORS = { " · ", ": ", " (", "  ", " › " };

    /** Substitution is restricted to templates authored by the app. */
    public static String format(Context c, String template, Object... args) {
        return String.format(c.getResources().getConfiguration().getLocales().get(0), label(c, template), args);
    }

    // Build logs, queue state and IPC keep their original text. Localize only at presentation.
    public static String progress(Context c, String detail) {
        Map<String, String> table = catalog(c);
        if (detail == null || table.isEmpty()) return detail;
        if (table.containsKey(detail)) return table.get(detail);
        for (String verb : PROGRESS_PREFIXES) {
            if (detail.startsWith(verb + " ") && !detail.startsWith("Checking the ")) {
                return table.getOrDefault(verb, verb) + " " + detail.substring(verb.length() + 1);
            }
        }
        int comma = detail.indexOf(", ");
        if (detail.startsWith("Getting the build kit, ")) {
            return label(c, detail.substring(0, comma)) + "  " + detail.substring(comma + 2).replace(" of ", " / ");
        }
        int colon = detail.indexOf(": ");
        if (colon > 0 && detail.contains(" of ") && table.containsKey(detail.substring(0, colon))) {
            return label(c, detail.substring(0, colon)) + "  " + detail.substring(colon + 2).replace(" of ", " / ").replace(" files", "");
        }
        return label(c, detail);
    }

    private static final String[] PROGRESS_PREFIXES = { "Unpacking", "Checking", "Building", "Waiting to build" };

    public static CharSequence display(Context c, CharSequence s) {
        if (s instanceof Spanned) return catalog(c).isEmpty() ? s : PUi.localizeJoined(c, (Spanned) s);
        return s == null ? null : label(c, s.toString());
    }

    static CharSequence[] choices(Context c, CharSequence[] items) {
        if (items == null) return null;
        CharSequence[] out = new CharSequence[items.length];
        for (int i = 0; i < items.length; ++i) out[i] = display(c, items[i]);
        return out;
    }

    /** Use the original only where the view is read back as a program identifier. */
    public static CharSequence source(TextView view) {
        Object original = view.getTag(R.id.ui_source);
        return original instanceof CharSequence ? (CharSequence) original : view.getText();
    }

    private static CharSequence render(TextView view, CharSequence text) {
        // TextView may set its own text again when applying a new style.
        if (text != null && text == view.getText()) return text;
        CharSequence out = display(view.getContext(), text);
        if (out != text || view.getTag(R.id.ui_source) != null) view.setTag(R.id.ui_source, out == text ? null : text);
        return out;
    }

    public static class Label extends TextView {
        public Label(Context c) { super(c); }
        public void literal(CharSequence text) {
            setTag(R.id.ui_source, null);
            super.setText(text, BufferType.NORMAL);
        }
        @Override public void setText(CharSequence text, BufferType type) { super.setText(render(this, text), type); }
    }

    public static class Action extends android.widget.Button {
        public Action(Context c) { super(c); }
        @Override public void setText(CharSequence text, BufferType type) { super.setText(render(this, text), type); }
    }

    public static final class Check extends android.widget.CheckBox {
        public Check(Context c) { super(c); }
        @Override public void setText(CharSequence text, BufferType type) { super.setText(render(this, text), type); }
    }

    public static final class Radio extends android.widget.RadioButton {
        public Radio(Context c) { super(c); }
        @Override public void setText(CharSequence text, BufferType type) { super.setText(render(this, text), type); }
    }
}
