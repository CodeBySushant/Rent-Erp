package com.renterp.domain.auth.service;

import com.renterp.common.exception.ApiException;
import com.renterp.common.validation.NepalPhone;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * What a user typed in the login field: an email address (it has an "@") or
 * a phone number (anything else). The phone is normalised the same way as at
 * sign-up ({@link NepalPhone#normalise}), so it is looked up in the form the
 * account stores. Input that is neither is refused before any lookup.
 */
public record LoginIdentifier(Kind kind, String value) {

    public enum Kind { EMAIL, PHONE }

    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    public static LoginIdentifier parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw ApiException.badRequest("IDENTIFIER_REQUIRED", "Enter your email address or phone number.");
        }
        String s = raw.strip();
        if (s.length() > 254) {
            throw ApiException.badRequest("INVALID_IDENTIFIER", "Enter a valid email address or phone number.");
        }
        if (s.contains("@")) {
            String email = s.toLowerCase(Locale.ROOT);
            if (!EMAIL.matcher(email).matches()) {
                throw ApiException.badRequest("INVALID_EMAIL", "Enter a valid email address.");
            }
            return new LoginIdentifier(Kind.EMAIL, email);
        }
        String phone = NepalPhone.normalise(s);
        if (phone == null) {
            throw ApiException.badRequest("INVALID_PHONE",
                    "Enter a valid email address, or a 10-digit mobile number starting with 97 or 98.");
        }
        return new LoginIdentifier(Kind.PHONE, phone);
    }

    public boolean isEmail() {
        return kind == Kind.EMAIL;
    }

    /** Per-account rate-limit bucket (the email one keeps its earlier name). */
    public String rateLimitKey() {
        return isEmail() ? "login-email:" + value : "login-phone:" + value;
    }

    /** Wrong password, worded for what was typed. */
    public ApiException invalidCredentials() {
        return ApiException.unauthorized("INVALID_CREDENTIALS",
                isEmail() ? "Incorrect email or password." : "Incorrect phone number or password.");
    }

    /**
     * No active account. For an email this stays the same as a wrong password
     * (as before). For a phone number the app says so plainly: sign-up already
     * tells whether a number is taken, so this reveals nothing new.
     */
    public ApiException noAccount() {
        return isEmail() ? invalidCredentials()
                : ApiException.unauthorized("PHONE_NOT_REGISTERED",
                        "No account uses this phone number. Check the number, or sign up.");
    }
}
