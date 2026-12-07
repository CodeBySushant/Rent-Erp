package com.renterp.common.validation;

/**
 * The one phone rule for the whole API (M15): a 10-digit Nepal mobile number
 * starting with 97 or 98. Use with {@code @Pattern(regexp = NepalPhone.REGEX,
 * message = NepalPhone.MESSAGE)}.
 */
public final class NepalPhone {

    public static final String REGEX = "^(97|98)\\d{8}$";

    public static final String MESSAGE = "Phone must be a valid 10-digit Nepal mobile number starting with 97 or 98";

    private static final java.util.regex.Pattern VALID = java.util.regex.Pattern.compile(REGEX);

    private NepalPhone() {
    }

    /**
     * The stored form of a number typed in any common way, or null when it is
     * not a Nepal mobile number. Spaces, dashes, dots and brackets are
     * ignored, and a +977 / 00977 / 977 country code or a single leading 0 is
     * dropped: "+977 981-234-5678", "009779812345678" and "09812345678" are
     * all "9812345678". Accounts store only this form, so a number matches
     * however it was typed at sign-up or login.
     */
    public static String normalise(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.strip().replaceAll("[\\s().-]", "");
        if (s.startsWith("+977")) {
            s = s.substring(4);
        } else if (s.startsWith("00977")) {
            s = s.substring(5);
        } else if (s.startsWith("977") && s.length() == 13) {
            s = s.substring(3);
        } else if (s.startsWith("0") && s.length() == 11) {
            s = s.substring(1);
        }
        return VALID.matcher(s).matches() ? s : null;
    }

    /** {@link #normalise} when the number is valid, else the text as typed (trimmed), for validation to reject. */
    public static String normaliseOrKeep(String raw) {
        String n = normalise(raw);
        return n != null ? n : (raw == null ? null : raw.strip());
    }
}
