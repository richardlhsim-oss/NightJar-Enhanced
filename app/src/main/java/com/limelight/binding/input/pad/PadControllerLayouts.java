package com.limelight.binding.input.pad;

import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Predicate;

/**
 * On-screen layouts that belong to one physical controller (Rubylight #154): a pad without trackpads or back buttons
 * brings the touch controls it lacks, and the full layout comes back when it goes. A controller is known by its model,
 * the key its button mapping uses ({@link com.limelight.binding.input.ControllerButtonMap#deviceKey}). Its layout is
 * kept per orientation in the on-screen controller's own preferences, beside the layouts for all games and for one
 * game, under its own prefix so an older build and the classic layouts' migration never read it as a game's.
 *
 * <p>Nothing here exists until the player saves a layout for a controller in the editor: without one the controls
 * show the layout for this game or all games, as before, and a connected pad hides them as before.
 */
public final class PadControllerLayouts {
    /** The prefix of a controller's layout for all games: "padlayout:landscape:usb:045e:028e". */
    static final String ROOT = "padlayout";
    /** The prefix of a controller's layout for one game: "padgamelayout:landscape:<gameKeyLen>:<gameKey>:<model>". */
    static final String GAME_ROOT = "padgamelayout";
    /** The prefix of the name a controller's layout was saved under, the connected controller's at the time. */
    static final String NAME = "padname";

    private PadControllerLayouts() {
    }

    /** The key of a controller model's layout in one orientation (all games). */
    public static String key(boolean landscape, String model) {
        return ROOT + ':' + (landscape ? PadLayoutKeys.LANDSCAPE : PadLayoutKeys.PORTRAIT) + ':' + model;
    }

    /**
     * The key of a controller model's layout in one orientation, scoped to {@code gameKey} when non-empty
     * (nightjar#282), or for all games when {@code gameKey} is null/empty. Length-prefixing {@code gameKey}
     * keeps parsing unambiguous even though both {@code model} (e.g. {@code usb:045e:028e}) and {@code gameKey}
     * may contain colons.
     */
    public static String key(boolean landscape, String model, String gameKey) {
        if (gameKey == null || gameKey.isEmpty()) return key(landscape, model);
        return GAME_ROOT + ':' + (landscape ? PadLayoutKeys.LANDSCAPE : PadLayoutKeys.PORTRAIT)
                + ':' + gameKey.length() + ':' + gameKey + ':' + model;
    }

    /** Extracts the controller model from a {@link #ROOT} or {@link #GAME_ROOT} preference key, or null. */
    static String extractModel(String key) {
        if (key == null) return null;
        if (key.startsWith(ROOT + ':')) {
            String rest = key.substring(ROOT.length() + 1);
            int colon = rest.indexOf(':');
            return colon < 0 ? null : rest.substring(colon + 1);
        }
        if (key.startsWith(GAME_ROOT + ':')) {
            String rest = key.substring(GAME_ROOT.length() + 1);
            int orientEnd = rest.indexOf(':');
            if (orientEnd < 0) return null;
            int lenStart = orientEnd + 1;
            int lenEnd = rest.indexOf(':', lenStart);
            if (lenEnd < 0) return null;
            int gameLen;
            try {
                gameLen = Integer.parseInt(rest.substring(lenStart, lenEnd));
            } catch (NumberFormatException e) {
                return null;
            }
            if (gameLen <= 0 || gameLen > rest.length() - lenEnd - 2) return null;
            int sep = lenEnd + 1 + gameLen;
            if (rest.charAt(sep) != ':') return null;
            String model = rest.substring(sep + 1);
            return model.isEmpty() ? null : model;
        }
        return null;
    }

    /** The key of the name a controller model's layout shows under in the settings. */
    public static String nameKey(String model) {
        return NAME + ':' + model;
    }

    /** Whether a controller model has an all-games layout of its own, in either orientation. */
    public static boolean has(SharedPreferences store, String model) {
        return model != null && (store.contains(key(true, model)) || store.contains(key(false, model)));
    }

    /** Whether a controller model has a layout specifically for {@code gameKey}, in either orientation (nightjar#282). */
    public static boolean hasForGame(SharedPreferences store, String model, String gameKey) {
        return model != null && gameKey != null && !gameKey.isEmpty()
                && (store.contains(key(true, model, gameKey)) || store.contains(key(false, model, gameKey)));
    }

    /** Whether a controller model has a layout for {@code gameKey} or for all games. */
    public static boolean hasAny(SharedPreferences store, String model, String gameKey) {
        return hasForGame(store, model, gameKey) || has(store, model);
    }

    private static boolean hasOtherGameLayout(SharedPreferences store, String model, String excludingGameKey) {
        String skipLand = excludingGameKey != null && !excludingGameKey.isEmpty()
                ? key(true, model, excludingGameKey) : null;
        String skipPort = excludingGameKey != null && !excludingGameKey.isEmpty()
                ? key(false, model, excludingGameKey) : null;
        String prefix = GAME_ROOT + ':';
        for (String key : store.getAll().keySet()) {
            if (!key.startsWith(prefix)) continue;
            if (key.equals(skipLand) || key.equals(skipPort)) continue;
            if (model.equals(extractModel(key))) return true;
        }
        return false;
    }

    /**
     * The controller whose layout the controls show: the last one to connect that has a layout of its own, so plugging
     * in a second pad with its own layout switches to it and unplugging it goes back. Null when none of them has one,
     * and then the controls show what they showed before this feature.
     *
     * @param connected the external controllers' models, in the order they connected
     */
    public static String choose(List<String> connected, Predicate<String> hasLayout) {
        if (connected == null) return null;
        for (int i = connected.size() - 1; i >= 0; i--) {
            String model = connected.get(i);
            if (model != null && hasLayout.test(model)) return model;
        }
        return null;
    }

    /**
     * The saved all-games layout text for a controller model in this orientation, or its other orientation's while
     * this one has none: a control keeps its place as a share of the screen, so the layout still fits after turning.
     */
    static String read(SharedPreferences store, boolean landscape, String model) {
        String text = store.getString(key(landscape, model), null);
        return text != null ? text : store.getString(key(!landscape, model), null);
    }

    /**
     * The saved layout text for a controller model in {@code gameKey} in this orientation, or its other orientation's
     * for that same game when no exact-orientation all-games layout for {@code model} takes precedence; null if no
     * controller+game layout applies in this orientation (nightjar#282).
     */
    static String readForGame(SharedPreferences store, boolean landscape, String model, String gameKey) {
        if (gameKey == null || gameKey.isEmpty()) return null;
        String exact = store.getString(key(landscape, model, gameKey), null);
        if (exact != null) return exact;
        // Do not let an older per-game layout from the other orientation shadow an all-games layout explicitly saved
        // in this orientation (e.g. after unchecking "Only for this game" in this orientation).
        if (store.contains(key(landscape, model))) return null;
        return store.getString(key(!landscape, model, gameKey), null);
    }

    /** Saves a controller model's all-games layout for this orientation under the name the settings list it by. */
    static void save(SharedPreferences.Editor edit, boolean landscape, String model, String name, String text) {
        save(edit, landscape, model, null, name, text);
    }

    /** Saves a controller model's layout (for {@code gameKey} when non-empty, else all games) for this orientation. */
    static void save(SharedPreferences.Editor edit, boolean landscape, String model, String gameKey,
                     String name, String text) {
        edit.putString(key(landscape, model, gameKey), text);
        edit.putString(nameKey(model), name == null || name.isEmpty() ? model : name);
    }

    /** The controller models with any layout of their own and the names they were saved under, sorted by name. */
    static List<String[]> saved(SharedPreferences store) {
        Map<String, String> byName = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (String key : store.getAll().keySet()) {
            String model = extractModel(key);
            if (model == null) continue;
            String name = store.getString(nameKey(model), model);
            byName.put(name + '\u0000' + model, model);
        }
        List<String[]> out = new ArrayList<>();
        for (Map.Entry<String, String> entry : byName.entrySet()) {
            String name = entry.getKey().substring(0, entry.getKey().indexOf('\u0000'));
            out.add(new String[] {entry.getValue(), name});
        }
        return out;
    }

    /** Forgets a controller model's layout for {@code gameKey} (both orientations), keeping other games' layouts. */
    static void removeForGame(SharedPreferences.Editor edit, SharedPreferences store, String model, String gameKey) {
        if (gameKey == null || gameKey.isEmpty()) return;
        edit.remove(key(true, model, gameKey)).remove(key(false, model, gameKey));
        if (!has(store, model) && !hasOtherGameLayout(store, model, gameKey)) {
            edit.remove(nameKey(model));
        }
    }

    /** Forgets a controller model's all-games layout (both orientations), keeping any per-game layouts for it. */
    static void removeAllGames(SharedPreferences.Editor edit, SharedPreferences store, String model) {
        edit.remove(key(true, model)).remove(key(false, model));
        if (!hasOtherGameLayout(store, model, null)) {
            edit.remove(nameKey(model));
        }
    }

    /** Forgets every layout kept for {@code model} (all-games and per-game, both orientations) and its name. */
    static void remove(SharedPreferences.Editor edit, SharedPreferences store, String model) {
        edit.remove(key(true, model)).remove(key(false, model)).remove(nameKey(model));
        String prefix = GAME_ROOT + ':';
        for (String key : store.getAll().keySet()) {
            if (key.startsWith(prefix) && model.equals(extractModel(key))) {
                edit.remove(key);
            }
        }
    }
}
