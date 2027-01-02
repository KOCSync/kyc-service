package com.influencer.kyc.core.domain.model;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class KycStatusTest {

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
