package com.influencer.kyc.core.domain.util;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** HMAC CCCD: normalize + hash — không plaintext, fail-fast khi thiếu key. */
class DocumentHashTest {

    private static final String KEY = "test-hmac-key";

    @Test
    void normalize_stripsSpacesDashesAndUppercases() {
        assertThat(DocumentHash.normalize("012 345-678 901")).isEqualTo("012345678901");
        assertThat(DocumentHash.normalize(" ab c ")).isEqualTo("ABC");
        assertThat(DocumentHash.normalize(null)).isNull();
    }

    @Test
    void of_isDeterministic_andDiffersByKey() {
        String hash1 = DocumentHash.of("012345678901", KEY);
        String hash2 = DocumentHash.of("012 345-678 901", KEY); // format khác, cùng normalize
        assertThat(hash1).isEqualTo(hash2);
        assertThat(hash1).hasSize(64).matches("[0-9a-f]+");
        assertThat(DocumentHash.of("012345678901", "other-key")).isNotEqualTo(hash1);
    }

    @Test
    void blankValue_returnsNull() {
        assertThat(DocumentHash.of(null, KEY)).isNull();
        assertThat(DocumentHash.of("   ", KEY)).isNull();
    }

    @Test
    void missingKey_throwsFailFast() {
        assertThatThrownBy(() -> DocumentHash.of("012345678901", ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("KYC_DOCUMENT_HMAC_KEY");
    }
}
