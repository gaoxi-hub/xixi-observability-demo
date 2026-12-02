package com.xixi.common.result;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.xixi.common.trace.TraceIdUtils;

/**
 * 统一响应体。
 *
 * @param code      响应码：200 成功；4xx、5xx 同 HTTP 状态码；业务异常用自己的业务码
 * @param message   提示信息
 * @param data      业务数据，失败时为 null
 * @param traceId   SkyWalking traceId，前端遇到问题时带上它就能在日志、链路里定位；没有链路时不输出
 * @param timestamp 服务端响应时间（毫秒时间戳）
 */
public record Result<T>(
        int code,
        String message,
        T data,
        @JsonInclude(JsonInclude.Include.NON_NULL) String traceId,
        long timestamp) {

    public static <T> Result<T> success() {
        return success(null);
    }

    public static <T> Result<T> success(T data) {
        return of(ResultCode.SUCCESS.getCode(), ResultCode.SUCCESS.getMessage(), data);
    }

    public static <T> Result<T> fail(ResultCode resultCode) {
        return fail(resultCode.getCode(), resultCode.getMessage());
    }

    public static <T> Result<T> fail(int code, String message) {
        return of(code, message, null);
    }

    private static <T> Result<T> of(int code, String message, T data) {
        return new Result<>(code, message, data, TraceIdUtils.current(), System.currentTimeMillis());
    }
}
