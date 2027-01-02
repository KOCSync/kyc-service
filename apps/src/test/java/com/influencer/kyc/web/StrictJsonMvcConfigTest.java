package com.influencer.kyc.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.InvalidFormatException;
import com.influencer.kyc.api.web.StrictJsonMvcConfig;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Converter MVC đọc chặt (số/boolean → String bị từ chối) nhưng ObjectMapper chung — dùng cho webhook Didit,
 * RestClient gọi service khác — vẫn giữ hành vi cũ.
 */
class StrictJsonMvcConfigTest {

    record Payload(String code, Integer qty) {
    }

    @Test
    void converterMvc_tuChoiSoVaBoolVaoString_nhungVanNhanChuoiVaoSo() throws Exception {
        ObjectMapper shared = new ObjectMapper();
        MappingJackson2HttpMessageConverter original = new MappingJackson2HttpMessageConverter(shared);
        List<HttpMessageConverter<?>> converters = new ArrayList<>(List.of(original));

        new StrictJsonMvcConfig().extendMessageConverters(converters);

        assertThat(converters.get(0)).isNotSameAs(original);
        ObjectMapper strict = ((MappingJackson2HttpMessageConverter) converters.get(0)).getObjectMapper();
        assertThatThrownBy(() -> strict.readValue("{\"code\":123}", Payload.class))
                .isInstanceOf(InvalidFormatException.class);
        assertThatThrownBy(() -> strict.readValue("{\"code\":1.5}", Payload.class))
                .isInstanceOf(InvalidFormatException.class);
        assertThatThrownBy(() -> strict.readValue("{\"code\":true}", Payload.class))
                .isInstanceOf(InvalidFormatException.class);
        assertThat(strict.readValue("{\"code\":\"123\",\"qty\":\"5\"}", Payload.class))
                .isEqualTo(new Payload("123", 5));

        // Mapper chung không bị đổi: webhook Didit/RestClient vẫn nhận số vào field String.
        assertThat(shared.readValue("{\"code\":123}", Payload.class)).isEqualTo(new Payload("123", null));
        assertThat(original.getObjectMapper()).isSameAs(shared);
    }
}
