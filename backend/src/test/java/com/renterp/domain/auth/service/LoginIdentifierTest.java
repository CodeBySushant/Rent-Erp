package com.renterp.domain.auth.service;

import com.renterp.common.exception.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The login field: an email or a phone number, told apart and normalised. */
class LoginIdentifierTest {

    @Test
    void anEmailIsLowerCasedAndTrimmed() {
        LoginIdentifier id = LoginIdentifier.parse("  Sita@Example.COM ");
        assertThat(id.kind()).isEqualTo(LoginIdentifier.Kind.EMAIL);
        assertThat(id.value()).isEqualTo("sita@example.com");
        assertThat(id.rateLimitKey()).isEqualTo("login-email:sita@example.com");
    }

    @Test
    void aPhoneIsNormalisedToTheStoredForm() {
        LoginIdentifier id = LoginIdentifier.parse("+977 981-234-5678");
        assertThat(id.kind()).isEqualTo(LoginIdentifier.Kind.PHONE);
        assertThat(id.value()).isEqualTo("9812345678");
        assertThat(id.rateLimitKey()).isEqualTo("login-phone:9812345678");
    }

    @Test
    void emptyInputIsRefused() {
        assertThatThrownBy(() -> LoginIdentifier.parse("  "))
                .isInstanceOf(ApiException.class)
                .extracting("code").isEqualTo("IDENTIFIER_REQUIRED");
        assertThatThrownBy(() -> LoginIdentifier.parse(null))
                .extracting("code").isEqualTo("IDENTIFIER_REQUIRED");
    }

    @Test
    void aBrokenEmailIsRefused() {
        assertThatThrownBy(() -> LoginIdentifier.parse("sita@example"))
                .extracting("code").isEqualTo("INVALID_EMAIL");
    }

    @Test
    void neitherAnEmailNorANepalMobileIsRefused() {
        assertThatThrownBy(() -> LoginIdentifier.parse("12345"))
                .extracting("code").isEqualTo("INVALID_PHONE");
        assertThatThrownBy(() -> LoginIdentifier.parse("sita"))
                .extracting("code").isEqualTo("INVALID_PHONE");
    }

    @Test
    void messagesFitWhatWasTyped() {
        ApiException email = LoginIdentifier.parse("sita@example.com").invalidCredentials();
        ApiException phone = LoginIdentifier.parse("9812345678").invalidCredentials();
        assertThat(email.getStatus()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(email.getMessage()).isEqualTo("Incorrect email or password.");
        assertThat(phone.getMessage()).isEqualTo("Incorrect phone number or password.");
        // An unknown email stays indistinguishable from a wrong password.
        assertThat(LoginIdentifier.parse("sita@example.com").noAccount().getCode())
                .isEqualTo("INVALID_CREDENTIALS");
        assertThat(LoginIdentifier.parse("9812345678").noAccount().getCode())
                .isEqualTo("PHONE_NOT_REGISTERED");
    }
}
