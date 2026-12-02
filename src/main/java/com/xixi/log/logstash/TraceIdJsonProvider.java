package com.xixi.log.logstash;

import org.apache.skywalking.apm.toolkit.trace.TraceContext;

import ch.qos.logback.classic.spi.ILoggingEvent;
import net.logstash.logback.composite.AbstractFieldJsonProvider;
import net.logstash.logback.composite.JsonWritingUtils;
import tools.jackson.core.JsonGenerator;

/**
 * 给 logstash-logback-encoder 输出的 JSON 加一个 SkyWalking traceId 字段。
 * 每输出一条日志时调用 TraceContext.traceId() 现取，字段名默认 traceId，可用 setFieldName 修改。
 *
 * traceId 的取值：有活跃链路时是完整 traceId；挂了 agent 但没有链路是 N/A；
 * agent 连不上 OAP 且 agent.keep_tracing=false 时是 Ignored_Trace；没挂 agent 时是空字符串。
 */
public class TraceIdJsonProvider extends AbstractFieldJsonProvider<ILoggingEvent> {

    public static final String DEFAULT_FIELD_NAME = "traceId";

    public TraceIdJsonProvider() {
        setFieldName(DEFAULT_FIELD_NAME);
    }

    @Override
    public void writeTo(JsonGenerator generator, ILoggingEvent event) {
        JsonWritingUtils.writeStringField(generator, getFieldName(), TraceContext.traceId());
    }
}
