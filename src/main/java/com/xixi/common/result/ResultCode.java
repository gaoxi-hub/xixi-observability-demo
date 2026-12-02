package com.xixi.common.result;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 统一响应码。
 * 4xx、5xx 与 HTTP 状态码含义一致；业务异常使用 BizException 自带的业务码（建议从 10000 起），不放在这里。
 */
@Getter
@RequiredArgsConstructor
public enum ResultCode {

    SUCCESS(200, "success"),
    BAD_REQUEST(400, "请求参数错误"),
    NOT_FOUND(404, "资源不存在"),
    METHOD_NOT_ALLOWED(405, "请求方法不支持"),
    INTERNAL_ERROR(500, "系统繁忙，请稍后再试");

    private final int code;
    private final String message;
}
