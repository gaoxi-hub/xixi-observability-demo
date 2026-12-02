package com.xixi.common.trace;

import org.apache.skywalking.apm.toolkit.trace.TraceContext;

/**
 * 取当前请求的 SkyWalking traceId。
 * 没挂 agent（空字符串）、没有活跃链路（N/A）、链路被忽略（Ignored_Trace）时返回 null。
 */
public final class TraceIdUtils {

    private TraceIdUtils() {
    }

    public static String current() {
        String traceId = TraceContext.traceId();
        if (traceId == null || traceId.isBlank()
                || "N/A".equals(traceId) || "Ignored_Trace".equals(traceId)) {
            return null;
        }
        return traceId;
    }
}
