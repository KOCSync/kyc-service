package com.influencer.kyc.core.domain.model;

import com.influencer.kyc.core.domain.exception.DiditException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Map status Didit → KycStatus (strict, case-sensitive, đủ 10 giá trị). */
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

    @Test
    void unknownOrWrongCase_failsClearly() {
        assertThatThrownBy(() -> KycStatus.fromDidit("approved"))
                .isInstanceOf(DiditException.class);
        assertThatThrownBy(() -> KycStatus.fromDidit("Approved "))
                .isInstanceOf(DiditException.class);
        assertThatThrownBy(() -> KycStatus.fromDidit("Something Else"))
                .isInstanceOf(DiditException.class);
        assertThatThrownBy(() -> KycStatus.fromDidit(""))
                .isInstanceOf(DiditException.class);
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
