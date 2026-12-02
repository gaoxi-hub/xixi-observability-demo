package com.xixi.controller;

import java.util.concurrent.CompletableFuture;

import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import org.apache.skywalking.apm.toolkit.trace.TraceContext;

import com.xixi.service.AsyncService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@RestController
@RequestMapping("test")
@RequiredArgsConstructor
public class TestController {

    private final AsyncService asyncService;
    // 字段名与 Bean 名一致，按名称注入同类型的两个线程池
    private final ThreadPoolTaskExecutor asyncExecutor;
    private final ThreadPoolTaskExecutor traceExecutor;

    @GetMapping("log")
    public String log(@RequestParam(name = "s") String s){
        log.debug("1-DEBUG");
        log.info("2-INFO");
        log.warn("3-WARN");
        log.error("4-ERROR");
        return s;
    }

    @GetMapping("async")
    public String async(@RequestParam(name = "s") String s) {
        log.info("controller before async, s={}", s);
        asyncService.doWork(s);
        log.info("controller after async, s={}", s);
        return s;
    }

    @GetMapping("async-trace")
    public String asyncTrace(@RequestParam(name = "s") String s) {
        log.info("controller before trace async, s={}, traceId={}", s, TraceContext.traceId());
        asyncService.doWorkWithTrace(s);
        log.info("controller after trace async, s={}", s);
        return s;
    }

    /** 用 CompletableFuture 分别提交到两个线程池，看 traceId 是否带过去 */
    @GetMapping("future")
    public String future(@RequestParam(name = "s") String s) {
        log.info("controller before future, s={}, traceId={}", s, TraceContext.traceId());

        CompletableFuture<Void> plain = CompletableFuture.runAsync(
                () -> log.info("future on asyncExecutor, s={}, traceId={}", s, TraceContext.traceId()),
                asyncExecutor);
        CompletableFuture<Void> wrapped = CompletableFuture.runAsync(
                () -> log.info("future on traceExecutor, s={}, traceId={}", s, TraceContext.traceId()),
                traceExecutor);

        CompletableFuture.allOf(plain, wrapped).join();
        log.info("controller after future, s={}", s);
        return s;
    }



    @GetMapping("testEx")
    public String testEx(){
        throw new RuntimeException("hello world");
    }

}
