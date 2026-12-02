package com.xixi.log.boot;

import org.apache.skywalking.apm.toolkit.trace.TraceContext;
import org.springframework.boot.json.JsonWriter.Members;
import org.springframework.boot.logging.structured.StructuredLoggingJsonMembersCustomizer;

/**
 * 给结构化 JSON 日志加一个 traceId 字段。
 * 每输出一行日志时调用 TraceContext.traceId()，没挂 agent 或没有活跃链路时是空值 / N/A。
 * 用于 Boot 3.4+ 内置的结构化日志，通过 application-prod.yml 的 logging.structured.json.customizer 引用。
 */
public class TraceIdJsonCustomizer implements StructuredLoggingJsonMembersCustomizer<Object> {

    @Override
    public void customize(Members<Object> members) {
        members.add("traceId", TraceContext::traceId);
    }
}
