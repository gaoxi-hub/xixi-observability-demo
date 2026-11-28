package com.xixi.task;

import org.apache.skywalking.apm.toolkit.trace.TraceContext;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import lombok.extern.slf4j.Slf4j;

@Slf4j
@Component
public class DemoScheduledTask {

    @Scheduled(initialDelay = 2000, fixedRate = 10000)
    public void run() {
        log.info("scheduled task start, traceId={}", TraceContext.traceId());
        log.info("scheduled task end");
    }
}
