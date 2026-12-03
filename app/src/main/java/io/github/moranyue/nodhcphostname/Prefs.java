package io.github.moranyue.nodhcphostname;

/**
 * Shared preference keys and the DHCP Option 55 (Parameter Request List) tables.
 *
 * <p>The same constants are used by the settings UI (which writes through
 * {@code io.github.libxposed.service.RemotePreferences}) and by {@link HookEntry}
 * (which reads the snapshot inside the hooked network stack process).
 */
public final class Prefs {

    /** Remote preferences group name. Must match on both sides. */
    public static final String GROUP = "config";

    public static final String KEY_ENABLED = "opt55_enabled";
    public static final String KEY_PROFILE = "opt55_profile";
    public static final String KEY_APPEND_REQUIRED = "opt55_append_required";

    /** Do not rewrite Option 55 at all. */
    public static final String PROFILE_OFF = "off";
    /** Generic Linux ISC dhclient. */
    public static final String PROFILE_LINUX = "linux";
    /** iOS / macOS. */
    public static final String PROFILE_APPLE = "apple";
    /** Windows 10 / 11. */
    public static final String PROFILE_WINDOWS = "windows";

    private Prefs() {
    }

    /**
     * Option 55 table for a profile, or {@code null} when the profile keeps the
     * value produced by the ROM.
     */
    public static byte[] tableFor(String profile) {
        if (PROFILE_LINUX.equals(profile)) {
            return new byte[]{1, 28, 2, 3, 15, 6, 119, 12, 44, 47, 26, 121, 42};
        }
        if (PROFILE_APPLE.equals(profile)) {
            return new byte[]{1, 121, 3, 6, 15, 119, (byte) 252};
        }
        if (PROFILE_WINDOWS.equals(profile)) {
            return new byte[]{1, 3, 6, 15, 31, 33, 43, 44, 46, 47, 119, 121, (byte) 249, (byte) 252};
        }
        // PROFILE_OFF and unknown values keep the original list.
        return null;
    }

    /**
     * Appends the options the DHCP client needs to obtain a working lease and to
     * renew it: 51 (lease time), 58 (renewal time), 59 (rebinding time).
     *
     * <p>Android's {@code DhcpClient} treats a missing option 51 as an infinite
     * lease and never schedules a renewal, so a table copied verbatim from a
     * desktop OS would work once and then silently stop renewing.
     */
    public static byte[] withRequiredOptions(byte[] table) {
        if (table == null) return null;
        int missing = 0;
        for (int required : new int[]{51, 58, 59}) {
            if (!contains(table, required)) missing++;
        }
        if (missing == 0) return table;

        byte[] result = new byte[table.length + missing];
        System.arraycopy(table, 0, result, 0, table.length);
        int at = table.length;
        for (int required : new int[]{51, 58, 59}) {
            if (!contains(table, required)) result[at++] = (byte) required;
        }
        return result;
    }

    public static boolean contains(byte[] table, int optionCode) {
        for (byte b : table) {
            if ((b & 0xff) == optionCode) return true;
        }
        return false;
    }

    public static String profileLabel(String profile) {
        if (PROFILE_LINUX.equals(profile)) return "Linux (ISC dhclient)";
        if (PROFILE_APPLE.equals(profile)) return "iOS / macOS";
        if (PROFILE_WINDOWS.equals(profile)) return "Windows 10 / 11";
        return "Disabled";
    }

    /** Renders a table as {@code 1, 3, 6, 15, ...} for the settings preview. */
    public static String describe(byte[] table) {
        if (table == null) return "";
        StringBuilder sb = new StringBuilder(table.length * 4);
        for (int i = 0; i < table.length; i++) {
            if (i > 0) sb.append(", ");
            sb.append(table[i] & 0xff);
        }
        return sb.toString();
    }
}
