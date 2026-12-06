package fr.claudegateway.runner.teamsuia;

import java.util.Locale;
import java.util.Optional;

/**
 * Une combinaison de touches lisible (« Ctrl+Alt+T ») traduite pour {@code RegisterHotKey} (F-283 / SF-283-04) :
 * modificateurs Windows et code de touche virtuelle. Au moins un modificateur parmi Ctrl / Alt / Win est exigé —
 * une lettre seule volerait la frappe de l'utilisateur.
 *
 * @param modifiers {@code MOD_ALT=1}, {@code MOD_CONTROL=2}, {@code MOD_SHIFT=4}, {@code MOD_WIN=8}
 * @param key       code de touche virtuelle Windows
 * @param label     forme normalisée (« Ctrl+Alt+T »)
 */
public record HotkeyCombo(int modifiers, int key, String label) {

    public static final String DEFAULT = "Ctrl+Alt+T";

    static final int ALT = 1;
    static final int CONTROL = 2;
    static final int SHIFT = 4;
    static final int WIN = 8;

    /** La combinaison, ou vide si elle n'est pas comprise. */
    public static Optional<HotkeyCombo> parse(String raw) {
        if (raw == null || raw.isBlank() || raw.length() > 32) {
            return Optional.empty();
        }
        int modifiers = 0;
        Integer key = null;
        String keyLabel = null;
        for (String part : raw.split("\\+")) {
            String p = part.strip().toUpperCase(Locale.ROOT);
            switch (p) {
                case "CTRL", "CONTROL", "CTL" -> modifiers |= CONTROL;
                case "ALT" -> modifiers |= ALT;
                case "SHIFT", "MAJ" -> modifiers |= SHIFT;
                case "WIN", "WINDOWS", "META" -> modifiers |= WIN;
                default -> {
                    if (key != null) {
                        return Optional.empty();
                    }
                    key = keyCode(p);
                    keyLabel = p;
                    if (key == null) {
                        return Optional.empty();
                    }
                }
            }
        }
        if (key == null || (modifiers & (CONTROL | ALT | WIN)) == 0) {
            return Optional.empty();
        }
        StringBuilder label = new StringBuilder();
        if ((modifiers & CONTROL) != 0) {
            label.append("Ctrl+");
        }
        if ((modifiers & ALT) != 0) {
            label.append("Alt+");
        }
        if ((modifiers & SHIFT) != 0) {
            label.append("Shift+");
        }
        if ((modifiers & WIN) != 0) {
            label.append("Win+");
        }
        label.append(keyLabel);
        return Optional.of(new HotkeyCombo(modifiers, key, label.toString()));
    }

    private static Integer keyCode(String p) {
        if (p.length() == 1) {
            char c = p.charAt(0);
            if ((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) {
                return (int) c;
            }
            return null;
        }
        if (p.matches("F([1-9]|1[0-2])")) {
            return 0x6F + Integer.parseInt(p.substring(1));
        }
        return null;
    }
}
