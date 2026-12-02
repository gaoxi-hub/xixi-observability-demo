package com.xixi.common.web.advice;

import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

import com.xixi.common.result.Result;

import lombok.RequiredArgsConstructor;
import tools.jackson.databind.json.JsonMapper;

/**
 * 把 controller 的返回值统一包装成 Result，controller 里直接返回业务数据即可。
 * 只作用于 com.xixi.controller 包，不影响 actuator 等其他端点。
 *
 * 不包装的情况：
 * - 返回值已经是 Result；
 * - 响应不是 JSON（文件下载、图片等，选中的转换器不是 JSON 也不是 String）。
 */
@RestControllerAdvice(basePackages = "com.xixi.controller")
@RequiredArgsConstructor
public class ResultResponseAdvice implements ResponseBodyAdvice<Object> {

    private final JsonMapper jsonMapper;

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        return true;
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType selectedContentType,
                                  Class<? extends HttpMessageConverter<?>> selectedConverterType,
                                  ServerHttpRequest request, ServerHttpResponse response) {
        if (body instanceof Result<?>) {
            return body;
        }

        // 返回 String 时，Spring 选中的是 StringHttpMessageConverter，它只能写 String，
        // 不能把 Result 对象交给它，所以这里手动序列化成 JSON 字符串，并把 Content-Type 改成 JSON
        if (StringHttpMessageConverter.class.isAssignableFrom(selectedConverterType)) {
            response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
            return jsonMapper.writeValueAsString(Result.success(body));
        }

        if (isJson(selectedContentType)) {
            return Result.success(body);
        }
        return body;
    }

    private boolean isJson(MediaType mediaType) {
        return mediaType != null
                && (MediaType.APPLICATION_JSON.isCompatibleWith(mediaType)
                || mediaType.getSubtype().endsWith("+json"));
    }
}
