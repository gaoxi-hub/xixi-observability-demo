package com.xixi.log.filter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;

import com.xixi.log.mask.SensitiveMasker;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;

/**
 * 统一打印入参、出参。
 *
 * 每个请求两条日志：
 *   [REQ]  方法 路径 ip query body            —— controller 执行之前，即使 controller 卡住或崩溃也能看到入参
 *   [RESP] 方法 路径 status cost body         —— 请求处理完（含异常转换后的统一响应）
 *
 * 只打印 JSON 请求体、JSON 响应体；文件上传、下载、表单等其他类型只打印基本信息。
 * 敏感字段脱敏，超长内容截断。想关掉：logging.level.com.xixi.log.filter=OFF。
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class WebLogFilter extends OncePerRequestFilter {

    /** 最多缓存、打印的请求体、响应体字节数，超过的不打印（避免大请求占用内存） */
    private static final int MAX_BODY_BYTES = 64 * 1024;
    /** 日志里最多打印的字符数，超过的截断 */
    private static final int MAX_LOG_CHARS = 2000;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        String accept = request.getHeader("Accept");
        return path.startsWith("/actuator")
                // SSE 是流式响应，不能被缓存
                || (accept != null && accept.contains(MediaType.TEXT_EVENT_STREAM_VALUE));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        long start = System.nanoTime();
        String method = request.getMethod();
        String uri = request.getRequestURI();

        HttpServletRequest requestToUse = request;
        String requestBody = "-";
        if (isJson(request.getContentType())) {
            long length = request.getContentLengthLong();
            if (length >= 0 && length <= MAX_BODY_BYTES) {
                CachedBodyHttpServletRequest cached = new CachedBodyHttpServletRequest(request);
                requestToUse = cached;
                requestBody = abbreviate(SensitiveMasker.maskJson(cached.bodyAsString()));
            } else {
                requestBody = "[body too large or unknown length, not logged] contentLength=" + length;
            }
        }
        String query = SensitiveMasker.maskQuery(request.getQueryString());

        log.atInfo()
                .addKeyValue("method", method)
                .addKeyValue("uri", uri)
                .log("[REQ] {} {} ip={} query={} body={}", method, uri, clientIp(request),
                        query == null ? "-" : query, requestBody);

        ContentCachingResponseWrapper responseWrapper = new ContentCachingResponseWrapper(response);
        try {
            chain.doFilter(requestToUse, responseWrapper);
        } finally {
            long costMs = (System.nanoTime() - start) / 1_000_000;
            int status = responseWrapper.getStatus();
            log.atInfo()
                    .addKeyValue("method", method)
                    .addKeyValue("uri", uri)
                    .addKeyValue("status", status)
                    .addKeyValue("costMs", costMs)
                    .log("[RESP] {} {} status={} cost={}ms body={}", method, uri, status, costMs,
                            responseBody(responseWrapper));
            // ContentCachingResponseWrapper 把响应体缓存了，必须在最后写回真正的响应，否则客户端收到空响应
            responseWrapper.copyBodyToResponse();
        }
    }

    private String responseBody(ContentCachingResponseWrapper response) {
        if (!isJson(response.getContentType())) {
            return "-";
        }
        byte[] content = response.getContentAsByteArray();
        if (content.length == 0) {
            return "-";
        }
        if (content.length > MAX_BODY_BYTES) {
            return "[body too large, not logged] size=" + content.length;
        }
        // JSON 默认是 UTF-8。不能用 response.getCharacterEncoding()：没显式设置时 Servlet 返回 ISO-8859-1，中文会乱码
        return abbreviate(SensitiveMasker.maskJson(new String(content, StandardCharsets.UTF_8)));
    }

    private boolean isJson(String contentType) {
        if (!StringUtils.hasText(contentType)) {
            return false;
        }
        try {
            MediaType mediaType = MediaType.parseMediaType(contentType);
            return MediaType.APPLICATION_JSON.isCompatibleWith(mediaType) || mediaType.getSubtype().endsWith("+json");
        } catch (Exception e) {
            return false;
        }
    }

    private String abbreviate(String text) {
        if (text == null || text.length() <= MAX_LOG_CHARS) {
            return text;
        }
        return text.substring(0, MAX_LOG_CHARS) + "...(truncated, total " + text.length() + " chars)";
    }

    private String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (StringUtils.hasText(forwarded)) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
