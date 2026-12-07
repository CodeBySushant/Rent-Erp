package com.renterp.domain.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

/**
 * POST /auth/login/password. {@code identifier} is the email address or the
 * phone number used at sign-up; {@code email} is what app versions before
 * this field send, and is used when {@code identifier} is missing.
 */
@Getter
@Setter
public class PasswordLoginRequest {

    @Size(max = 254, message = "Email or phone number is too long")
    private String identifier;

    @Size(max = 254, message = "Email is too long")
    private String email;

    @NotBlank(message = "Password is required")
    private String password;

    /** What was typed in the login field. */
    public String loginId() {
        return identifier != null && !identifier.isBlank() ? identifier : email;
    }
}
