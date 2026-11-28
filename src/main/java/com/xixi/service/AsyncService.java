package com.xixi.service;

import org.apache.skywalking.apm.toolkit.trace.TraceContext;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import com.xixi.config.ThreadPoolConfig;

import lombok.extern.slf4j.Slf4j;

@Slf4j
@Service
public class AsyncService {

    @Async(ThreadPoolConfig.ASYNC_EXECUTOR)
    public void doWork(String s) {
        log.info("async start, s={}", s);
        try {
            Thread.sleep(500);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("async interrupted, s={}", s);
            return;
        }
        log.info("async end, s={}", s);
    }

    /** 使用带 RunnableWrapper 的线程池，并在日志里显式打印 TraceContext.traceId() */
    @Async(ThreadPoolConfig.TRACE_EXECUTOR)
    public void doWorkWithTrace(String s) {
        log.info("trace async start, s={}, traceId={}", s, TraceContext.traceId());
        try {
            Thread.sleep(500);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("trace async interrupted, s={}", s);
            return;
        }
        log.info("trace async end, s={}, traceId={}", s, TraceContext.traceId());
    }
}
