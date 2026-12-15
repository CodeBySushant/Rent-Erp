package com.renterp.domain.property.service;

import com.renterp.common.exception.InvalidOperationException;
import com.renterp.domain.moveout.entity.MoveOutCharge;
import com.renterp.domain.moveout.service.SettlementService;
import com.renterp.domain.property.dto.UpdatePropertyRequest;
import com.renterp.domain.property.entity.Property;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Batch 42: the Penalties and Vacancy settings saved on the property. */
class PolicySettingsTest {

    private static BigDecimal rs(String v) {
        return new BigDecimal(v);
    }

    private static Property withFee() {
        return Property.builder().penaltyType(Property.PenaltyType.FIXED).penaltyAmount(rs("200"))
                .penaltyCapAmount(rs("1000")).build();
    }

    @Test
    void aCapOfZeroMeansNoCap() {
        Property p = withFee();
        UpdatePropertyRequest r = new UpdatePropertyRequest();
        r.setPenaltyCapAmount(BigDecimal.ZERO);
        PropertyService.applyPolicies(p, r);
        assertThat(p.getPenaltyCapAmount()).isNull();
        assertThat(p.getPenaltyAmount()).isEqualByComparingTo("200");
    }

    @Test
    void turningLateFeesOffClearsTheirAmountAndCap() {
        Property p = withFee();
        p.setPenaltyType(Property.PenaltyType.NONE);
        UpdatePropertyRequest r = new UpdatePropertyRequest();
        r.setPenaltyType(Property.PenaltyType.NONE);
        PropertyService.applyPolicies(p, r);
        assertThat(p.getPenaltyAmount()).isNull();
        assertThat(p.getPenaltyCapAmount()).isNull();
    }

    @Test
    void lateFeesOnNeedAnAmount() {
        Property p = Property.builder().penaltyType(Property.PenaltyType.PERCENTAGE).build();
        UpdatePropertyRequest r = new UpdatePropertyRequest();
        r.setPenaltyType(Property.PenaltyType.PERCENTAGE);
        assertThatThrownBy(() -> PropertyService.applyPolicies(p, r))
                .isInstanceOf(InvalidOperationException.class).hasMessageContaining("late fee amount");
        // Another setting (a rename) is not blocked by older data.
        PropertyService.applyPolicies(p, new UpdatePropertyRequest());
    }

    @Test
    void theMoveOutChargeIsSetAndRemovedWithZero() {
        Property p = Property.builder().build();
        UpdatePropertyRequest r = new UpdatePropertyRequest();
        r.setMoveOutChargeAmount(rs("1500"));
        PropertyService.applyPolicies(p, r);
        assertThat(p.getMoveOutChargeAmount()).isEqualByComparingTo("1500");
        r.setMoveOutChargeAmount(BigDecimal.ZERO);
        PropertyService.applyPolicies(p, r);
        assertThat(p.getMoveOutChargeAmount()).isNull();
    }

    @Test
    void theMoveOutChargeIsOfferedUntilAddedOrBilled() {
        Property p = Property.builder().moveOutChargeAmount(rs("1500")).build();
        assertThat(SettlementService.suggestedMoveOutCharge(p, List.of(), false)).isEqualByComparingTo("1500");
        MoveOutCharge added = MoveOutCharge.builder().description(" move-out charge ").amount(rs("1500")).build();
        assertThat(SettlementService.suggestedMoveOutCharge(p, List.of(added), false)).isNull();
        assertThat(SettlementService.suggestedMoveOutCharge(p, List.of(), true)).isNull();
        assertThat(SettlementService.suggestedMoveOutCharge(Property.builder().build(), List.of(), false)).isNull();
    }
}
