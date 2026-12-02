package com.xixi.controller;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.xixi.common.exception.BizException;
import com.xixi.dto.EchoRequest;
import com.xixi.dto.EchoResponse;

/**
 * 演示统一响应、统一异常处理、入参出参日志。
 * 方法直接返回业务对象即可，由 ResultResponseAdvice 包装成 Result。
 */
@RestController
@RequestMapping("demo")
public class DemoController {

    /** 请求体、响应体都会被打印；请求体里的 password 会被脱敏 */
    @PostMapping("echo")
    public EchoResponse echo(@RequestBody EchoRequest request) {
        return new EchoResponse(request.name(), request.password() == null ? 0 : request.password().length());
    }

    /** 业务异常：HTTP 200，Result.code 是业务码 */
    @GetMapping("biz-error")
    public String bizError() {
        throw new BizException(10001, "余额不足");
    }

    /** 未预期的异常：HTTP 500，响应里不暴露细节，堆栈写日志 */
    @GetMapping("error")
    public String error() {
        throw new IllegalStateException("boom");
    }
}
