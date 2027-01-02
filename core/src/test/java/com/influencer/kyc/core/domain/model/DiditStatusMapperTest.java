package com.influencer.kyc.core.domain.model;

import com.influencer.kyc.core.domain.exception.DiditException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Bảng so khớp chung status Didit → KycStatus (đủ 10 giá trị, lạ, hoa/thường, khoảng trắng). */
class DiditStatusMapperTest {

    @Test
    void mapsAllDocumentedDiditStatuses() {
        assertThat(DiditStatusMapper.map("Not Started")).isEqualTo(KycStatus.NOT_STARTED);
        assertThat(DiditStatusMapper.map("In Progress")).isEqualTo(KycStatus.IN_PROGRESS);
        assertThat(DiditStatusMapper.map("Awaiting User")).isEqualTo(KycStatus.AWAITING_USER);
        assertThat(DiditStatusMapper.map("Approved")).isEqualTo(KycStatus.APPROVED);
        assertThat(DiditStatusMapper.map("Declined")).isEqualTo(KycStatus.DECLINED);
        assertThat(DiditStatusMapper.map("In Review")).isEqualTo(KycStatus.IN_REVIEW);
        assertThat(DiditStatusMapper.map("Resubmitted")).isEqualTo(KycStatus.RESUBMITTED);
        assertThat(DiditStatusMapper.map("Abandoned")).isEqualTo(KycStatus.ABANDONED);
        assertThat(DiditStatusMapper.map("Expired")).isEqualTo(KycStatus.EXPIRED);
        assertThat(DiditStatusMapper.map("Kyc Expired")).isEqualTo(KycStatus.KYC_EXPIRED);
    }

    @ParameterizedTest(name = "bảng đủ: ''{0}'' → {1}")
    @CsvSource(delimiter = '|', value = {
            "Not Started|NOT_STARTED", "In Progress|IN_PROGRESS", "Awaiting User|AWAITING_USER",
            "Approved|APPROVED", "Declined|DECLINED", "In Review|IN_REVIEW", "Resubmitted|RESUBMITTED",
            "Abandoned|ABANDONED", "Expired|EXPIRED", "Kyc Expired|KYC_EXPIRED"
    })
    void everyKnownStatusMapsTheSameViaMapAndTryMap(String raw, KycStatus expected) {
        assertThat(DiditStatusMapper.map(raw)).isEqualTo(expected);
        assertThat(DiditStatusMapper.tryMap(raw)).contains(expected);
        assertThat(DiditStatusMapper.tryMap(raw.toUpperCase())).contains(expected);
        assertThat(DiditStatusMapper.tryMap(raw.toLowerCase())).contains(expected);
        assertThat(DiditStatusMapper.tryMap("  " + raw.replace(" ", "   ") + "\t")).contains(expected);
    }

    @Test
    void everyKycStatusIsReachableFromDidit() {
        for (KycStatus status : KycStatus.values()) {
            String didit = status == KycStatus.KYC_EXPIRED ? "Kyc Expired"
                    : status.name().replace('_', ' ');
            assertThat(DiditStatusMapper.tryMap(didit)).as(status.name()).contains(status);
        }
    }

    @ParameterizedTest(name = "lạ/rỗng ''{0}'' → tryMap rỗng")
    @ValueSource(strings = {"Something Else", "Approvedd", "KycExpired", "Kyc_Expired", "NOT_STARTED",
            "Pending", "AWAITING_WEBHOOK", "CREATING", "", "   ", "\u00A0"})
    void unknownOrBlank_tryMapIsEmpty(String diditStatus) {
        assertThat(DiditStatusMapper.tryMap(diditStatus)).isEmpty();
    }

    @Test
    void null_tryMapIsEmpty_andIsBlank() {
        assertThat(DiditStatusMapper.tryMap(null)).isEmpty();
        assertThat(DiditStatusMapper.isBlank(null)).isTrue();
        assertThat(DiditStatusMapper.isBlank(" \t\u00A0")).isTrue();
        assertThat(DiditStatusMapper.isBlank("Pending")).isFalse();
    }

    @Test
    void unknownStatusMessageDoesNotEchoRawValue() {
        assertThatThrownBy(() -> DiditStatusMapper.map("secret-ish raw value"))
                .isInstanceOf(DiditException.class).hasMessageNotContaining("secret-ish");
    }

    @ParameterizedTest(name = "''{0}'' → {1}")
    @CsvSource(delimiter = '|', value = {
            "approved|APPROVED",
            "APPROVED|APPROVED",
            "' Approved '|APPROVED",
            "Kyc Expired|KYC_EXPIRED",
            "KYC Expired|KYC_EXPIRED",
            "kyc expired|KYC_EXPIRED",
            "'KYC   Expired'|KYC_EXPIRED",
            "'In<TAB>Review'|IN_REVIEW",
            "NOT STARTED|NOT_STARTED",
            "awaiting user|AWAITING_USER",
            "'  in progress<LF>'|IN_PROGRESS",
            "'Kyc<NBSP>Expired'|KYC_EXPIRED",
            "'<NBSP>Approved<NBSP>'|APPROVED"
    })
    void matchingIgnoresCaseAndExtraWhitespace(String raw, KycStatus expected) {
        String diditStatus = raw.replace("<TAB>", "\t").replace("<LF>", "\n").replace("<NBSP>", "\u00A0");
        assertThat(DiditStatusMapper.map(diditStatus)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "''{0}'' → DiditException")
    @ValueSource(strings = {"Something Else", "Approvedd", "KycExpired", "Kyc_Expired", "InReview",
            "Not-Started", "Pending", "", "   ", "\t", "\u00A0", "\u2003"})
    void unknownOrBlank_failsClearly(String diditStatus) {
        assertThatThrownBy(() -> DiditStatusMapper.map(diditStatus))
                .isInstanceOf(DiditException.class);
    }

    @Test
    void null_failsClearly() {
        assertThatThrownBy(() -> DiditStatusMapper.map(null))
                .isInstanceOf(DiditException.class);
    }
}
