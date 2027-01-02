package com.influencer.kyc.api.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.cfg.CoercionAction;
import com.fasterxml.jackson.databind.cfg.CoercionInputShape;
import com.fasterxml.jackson.databind.type.LogicalType;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;

/**
 * Body JSON của REST API: số hoặc boolean gửi vào field String ("reason":123, "note":true) → 400,
 * không tự đổi thành chuỗi. Chiều ngược lại (chuỗi "10" vào field số) vẫn nhận như cũ để không vỡ FE/mobile.
 *
 * <p>Chỉ áp cho converter của Spring MVC (thay bằng converter mới dùng ObjectMapper copy), không đổi bean
 * ObjectMapper chung. Webhook Didit đọc body thô (byte[]) và client gọi Didit/koc-service dùng mapper
 * riêng nên không bị ảnh hưởng.</p>
 */
@Configuration
public class StrictJsonMvcConfig implements WebMvcConfigurer {

    @Override
    public void extendMessageConverters(List<HttpMessageConverter<?>> converters) {
        for (int i = 0; i < converters.size(); i++) {
            if (converters.get(i) instanceof MappingJackson2HttpMessageConverter jackson) {
                ObjectMapper strict = jackson.getObjectMapper().copy();
                strict.coercionConfigFor(LogicalType.Textual)
                        .setCoercion(CoercionInputShape.Integer, CoercionAction.Fail)
                        .setCoercion(CoercionInputShape.Float, CoercionAction.Fail)
                        .setCoercion(CoercionInputShape.Boolean, CoercionAction.Fail);
                MappingJackson2HttpMessageConverter replacement = new MappingJackson2HttpMessageConverter(strict);
                replacement.setSupportedMediaTypes(jackson.getSupportedMediaTypes());
                converters.set(i, replacement);
            }
        }
    }
}
