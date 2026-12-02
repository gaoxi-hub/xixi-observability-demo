package com.xixi.common.web.advice;

import java.util.stream.Collectors;

import org.apache.skywalking.apm.toolkit.trace.ActiveSpan;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import com.xixi.common.exception.BizException;
import com.xixi.common.result.Result;
import com.xixi.common.result.ResultCode;

import lombok.extern.slf4j.Slf4j;

/**
 * 全局异常处理：所有异常都转成统一响应 Result。
 *
 * 继承 ResponseEntityExceptionHandler，Spring MVC 自带的异常（参数缺失、类型不匹配、请求体解析失败、
 * 404、405、415 等）都会走 handleExceptionInternal，HTTP 状态码保持正确。
 *
 * 约定：
 * - BizException：HTTP 200，Result.code 是业务码；
 * - Spring MVC 自带的 4xx：HTTP 状态码和 Result.code 一致；
 * - 其他未预期的异常：HTTP 500，Result.code=500，响应里不暴露异常细节，堆栈只写日志。
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    @ExceptionHandler(BizException.class)
    public ResponseEntity<Result<Void>> handleBiz(BizException e, WebRequest request) {
        log.warn("业务异常 {} code={}, message={}", describe(request), e.getCode(), e.getMessage());
        return ResponseEntity.ok(Result.fail(e.getCode(), e.getMessage()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Result<Void>> handleUnexpected(Exception e, WebRequest request) {
        log.error("未处理的异常 {}", describe(request), e);
        // 在 SkyWalking 里把当前链路标记为失败
        ActiveSpan.error(e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Result.fail(ResultCode.INTERNAL_ERROR));
    }

    /** Spring MVC 自带异常的统一出口：把默认的 ProblemDetail 换成 Result */
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(Exception ex, Object body, HttpHeaders headers,
                                                             HttpStatusCode statusCode, WebRequest request) {
        String message = resolveMessage(ex, body, statusCode);
        if (statusCode.is5xxServerError()) {
            log.error("MVC 异常 {} status={}", describe(request), statusCode.value(), ex);
            ActiveSpan.error(ex);
        } else {
            log.warn("请求异常 {} status={}, message={}", describe(request), statusCode.value(), message);
        }
        HttpHeaders responseHeaders = new HttpHeaders();
        responseHeaders.putAll(headers);
        responseHeaders.setContentType(MediaType.APPLICATION_JSON);
        return new ResponseEntity<>(Result.fail(statusCode.value(), message), responseHeaders, statusCode);
    }

    private String resolveMessage(Exception ex, Object body, HttpStatusCode statusCode) {
        if (ex instanceof MethodArgumentNotValidException validEx) {
            String fields = validEx.getBindingResult().getFieldErrors().stream()
                    .map(error -> error.getField() + ": " + error.getDefaultMessage())
                    .collect(Collectors.joining("; "));
            if (!fields.isBlank()) {
                return fields;
            }
        }
        // ProblemDetail 的 detail 是 Spring 生成的、可以安全展示的描述，例如 "Required parameter 's' is not present."
        ProblemDetail problemDetail = body instanceof ProblemDetail pd ? pd
                : ex instanceof ErrorResponse errorResponse ? errorResponse.getBody() : null;
        if (problemDetail != null && problemDetail.getDetail() != null && !problemDetail.getDetail().isBlank()) {
            return problemDetail.getDetail();
        }
        HttpStatus status = HttpStatus.resolve(statusCode.value());
        return status != null ? status.getReasonPhrase() : ResultCode.BAD_REQUEST.getMessage();
    }

    private String describe(WebRequest request) {
        if (request instanceof ServletWebRequest servletRequest) {
            return servletRequest.getHttpMethod() + " " + servletRequest.getRequest().getRequestURI();
        }
        return "";
    }
}
