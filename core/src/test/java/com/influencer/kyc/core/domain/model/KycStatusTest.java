package com.influencer.kyc.core.domain.model;

import com.influencer.kyc.core.domain.exception.DiditException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Map status Didit → KycStatus (đủ 10 giá trị, không phân biệt hoa thường/khoảng trắng). */
class KycStatusTest {

    @Test
    void mapsAllDocumentedDiditStatuses() {
        assertThat(KycStatus.fromDidit("Not Started")).isEqualTo(KycStatus.NOT_STARTED);
        assertThat(KycStatus.fromDidit("In Progress")).isEqualTo(KycStatus.IN_PROGRESS);
        assertThat(KycStatus.fromDidit("Awaiting User")).isEqualTo(KycStatus.AWAITING_USER);
        assertThat(KycStatus.fromDidit("Approved")).isEqualTo(KycStatus.APPROVED);
        assertThat(KycStatus.fromDidit("Declined")).isEqualTo(KycStatus.DECLINED);
        assertThat(KycStatus.fromDidit("In Review")).isEqualTo(KycStatus.IN_REVIEW);
        assertThat(KycStatus.fromDidit("Resubmitted")).isEqualTo(KycStatus.RESUBMITTED);
        assertThat(KycStatus.fromDidit("Abandoned")).isEqualTo(KycStatus.ABANDONED);
        assertThat(KycStatus.fromDidit("Expired")).isEqualTo(KycStatus.EXPIRED);
        assertThat(KycStatus.fromDidit("Kyc Expired")).isEqualTo(KycStatus.KYC_EXPIRED);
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
        assertThat(KycStatus.fromDidit(diditStatus)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "''{0}'' → DiditException")
    @ValueSource(strings = {"Something Else", "Approvedd", "KycExpired", "Kyc_Expired", "InReview",
            "Not-Started", "Pending", "", "   ", "\t", "\u00A0", "\u2003"})
    void unknownOrBlank_failsClearly(String diditStatus) {
        assertThatThrownBy(() -> KycStatus.fromDidit(diditStatus))
                .isInstanceOf(DiditException.class);
    }

    @Test
    void null_failsClearly() {
        assertThatThrownBy(() -> KycStatus.fromDidit(null))
                .isInstanceOf(DiditException.class);
    }

    @Test
    void terminal_isOnlyDecidedStates() {
        assertThat(KycStatus.APPROVED.isTerminal()).isTrue();
        assertThat(KycStatus.DECLINED.isTerminal()).isTrue();
        assertThat(KycStatus.IN_REVIEW.isTerminal()).isTrue();
        assertThat(KycStatus.ABANDONED.isTerminal()).isTrue();

        assertThat(KycStatus.NOT_STARTED.isTerminal()).isFalse();
        assertThat(KycStatus.IN_PROGRESS.isTerminal()).isFalse();
        assertThat(KycStatus.AWAITING_USER.isTerminal()).isFalse();
        assertThat(KycStatus.RESUBMITTED.isTerminal()).isFalse();
        assertThat(KycStatus.EXPIRED.isTerminal()).isFalse();
        assertThat(KycStatus.KYC_EXPIRED.isTerminal()).isFalse();
    }
}
