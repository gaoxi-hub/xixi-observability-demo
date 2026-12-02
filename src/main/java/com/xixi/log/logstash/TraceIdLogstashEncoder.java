package com.xixi.log.logstash;

import net.logstash.logback.encoder.LogstashEncoder;

/**
 * 在 LogstashEncoder 的基础上，自动带上 SkyWalking 的 traceId 字段。
 * logback 配置里只需要把 encoder 的 class 换成这个类，不用再写 traceId 相关的 provider 或 pattern。
 *
 * 说明：logback 在 Spring 容器之前初始化，所以这里不能用 @Configuration 或 @Bean，
 * 只能是一个由 logback XML 按类名实例化的普通类。
 */
public class TraceIdLogstashEncoder extends LogstashEncoder {

    public TraceIdLogstashEncoder() {
        addProvider(new TraceIdJsonProvider());
    }
}
