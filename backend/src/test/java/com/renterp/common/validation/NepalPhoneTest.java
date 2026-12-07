package com.renterp.common.validation;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** One stored form for a phone number, however it was typed. */
class NepalPhoneTest {

    @Test
    void theStoredFormStaysAsItIs() {
        assertThat(NepalPhone.normalise("9812345678")).isEqualTo("9812345678");
        assertThat(NepalPhone.normalise("9701234567")).isEqualTo("9701234567");
    }

    @Test
    void countryCodesSpacesDashesAndALeadingZeroAreDropped() {
        assertThat(NepalPhone.normalise("+977 981-234-5678")).isEqualTo("9812345678");
        assertThat(NepalPhone.normalise("+9779812345678")).isEqualTo("9812345678");
        assertThat(NepalPhone.normalise("009779812345678")).isEqualTo("9812345678");
        assertThat(NepalPhone.normalise("9779812345678")).isEqualTo("9812345678");
        assertThat(NepalPhone.normalise("(981) 234.5678")).isEqualTo("9812345678");
        assertThat(NepalPhone.normalise("09812345678")).isEqualTo("9812345678");
        assertThat(NepalPhone.normalise("  9812345678  ")).isEqualTo("9812345678");
    }

    @Test
    void anythingElseIsNotANepalMobile() {
        assertThat(NepalPhone.normalise(null)).isNull();
        assertThat(NepalPhone.normalise("")).isNull();
        assertThat(NepalPhone.normalise("981234567")).isNull();
        assertThat(NepalPhone.normalise("98123456789")).isNull();
        assertThat(NepalPhone.normalise("9612345678")).isNull();
        assertThat(NepalPhone.normalise("+91 9812345678")).isNull();
        assertThat(NepalPhone.normalise("98123abc78")).isNull();
    }

    @Test
    void anInvalidNumberIsKeptAsTypedForValidationToRefuse() {
        assertThat(NepalPhone.normaliseOrKeep(" +977 9812345678 ")).isEqualTo("9812345678");
        assertThat(NepalPhone.normaliseOrKeep(" 12345 ")).isEqualTo("12345");
        assertThat(NepalPhone.normaliseOrKeep(null)).isNull();
    }
}
