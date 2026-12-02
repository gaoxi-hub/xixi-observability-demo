package com.xixi.common.exception;

import com.xixi.common.result.ResultCode;

import lombok.Getter;

/**
 * 业务异常：预期内的业务失败（如余额不足、订单不存在），由 GlobalExceptionHandler 转成统一响应。
 * 不记录堆栈（writableStackTrace=false），业务异常很常见，堆栈没有排查价值，还会拖慢性能。
 */
@Getter
public class BizException extends RuntimeException {

    private final int code;

    public BizException(int code, String message) {
        super(message, null, false, false);
        this.code = code;
    }

    public BizException(ResultCode resultCode) {
        this(resultCode.getCode(), resultCode.getMessage());
    }
}
