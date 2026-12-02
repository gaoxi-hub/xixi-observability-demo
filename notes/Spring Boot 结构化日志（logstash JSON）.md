# Spring Boot 结构化日志（logstash JSON 格式）

> 适用版本：Spring Boot 3.4+（本项目 4.0.9）。不需要引入 `logstash-logback-encoder`。
> 文中的输出都是本项目实际运行得到的结果（prod profile，Boot 4.0.9）。

## 1. 它输出的是 JSON 吗

是。`logstash` 是 Boot 内置的一种 JSON 格式，**每条日志一行 JSON**（NDJSON），没有换行和缩进，容器采集器按行读取即可，不需要再写正则解析。

Boot 内置三种格式，通过 `logging.structured.format.console` 选择：

| 值 | 风格 |
|---|---|
| `logstash` | Logstash 习惯的字段名（`@timestamp`、`logger_name` 等），本项目使用 |
| `ecs` | Elastic Common Schema（`log.level`、`service.name` 等） |
| `gelf` | Graylog 格式 |

## 2. 输出了哪些字段

一条普通日志：

```json
{"@timestamp":"2026-11-28T17:20:46.736217+08:00","@version":"1","message":"DEMO plain","logger_name":"com.xixi.task.TmpJsonDemo","thread_name":"main","level":"INFO","level_value":20000,"traceId":""}
```

### 固定字段

| 字段 | 含义 |
|---|---|
| `@timestamp` | 带时区的 ISO 时间 |
| `@version` | 固定为 `"1"` |
| `message` | 已格式化好的日志消息 |
| `logger_name` | logger 全名 |
| `thread_name` | 线程名 |
| `level` | 级别名：`INFO`、`WARN`、`ERROR` 等 |
| `level_value` | 级别数值：INFO=20000，WARN=30000，ERROR=40000 |

### 按条件出现的字段

| 字段 | 什么时候出现 |
|---|---|
| MDC 里的键，如 `userId` | 代码里 `MDC.put("userId", ...)` 之后，MDC 的每个键值都作为**顶层字段**输出 |
| `addKeyValue` 的键，如 `orderId`、`amount` | 用 SLF4J fluent API 加的键值，同样是顶层字段，数字保持数字类型 |
| `tags`（字符串数组） | 日志带了 Marker 时，如 `"tags":["AUDIT"]` |
| `stack_trace`（字符串） | 日志带异常时 |

实测输出：

```json
{"...":"...","message":"DEMO with mdc","level":"INFO","userId":"u-1001","traceId":""}
{"...":"...","message":"DEMO with keyvalue","level":"INFO","orderId":"o-9","amount":12,"traceId":""}
{"...":"...","message":"DEMO with marker","level":"INFO","tags":["AUDIT"],"traceId":""}
{"...":"...","message":"DEMO with exception","level":"ERROR","stack_trace":"java.lang.IllegalStateException: boom\n\tat ...\nCaused by: java.lang.RuntimeException: root cause\n\t... 26 common frames omitted","traceId":""}
```

要点：

- **堆栈是一个字符串字段**（`stack_trace`），换行用 `\n` 转义，所以整条异常日志仍然是一行，不会被采集器拆成多条。
- **不包含**应用名、环境、进程号等信息。需要的话自己加，见第 3 节。
- 以上字段名只对 `logstash` 格式成立，`ecs`、`gelf` 的字段名不同。

## 3. 如何自定义字段

三种方式，从简单到灵活：

### 方式一：属性，加固定值（最简单）

```yaml
logging:
  structured:
    json:
      add:
        env: prod
        service: ${spring.application.name}   # 可以引用其他属性
```

输出多了 `"service":"xixi-observability-demo","env":"prod"`。

### 方式二：属性，改名和过滤字段

```yaml
logging:
  structured:
    json:
      rename:
        logger_name: logger        # 字段改名
      exclude: level_value,@version # 去掉字段（逗号分隔）
      # include: ...               # 反过来，只保留指定字段
```

实测结果：`@version`、`level_value` 消失，`logger_name` 变成 `logger`。

### 方式三：customizer，加动态值（值每条日志都不同）

固定值用属性就够了。**值要在每条日志输出时现算**（比如 traceId），要写一个 `StructuredLoggingJsonMembersCustomizer`。本项目的实现：

```java
package com.xixi.log.boot;

public class TraceIdJsonCustomizer implements StructuredLoggingJsonMembersCustomizer<Object> {

    @Override
    public void customize(Members<Object> members) {
        // 传的是方法引用，每输出一条日志就调用一次 TraceContext.traceId()
        members.add("traceId", TraceContext::traceId);
    }
}
```

用属性指定（写**完整类名**，移动或改包名后要同步改）：

```yaml
logging:
  structured:
    json:
      customizer: com.xixi.log.boot.TraceIdJsonCustomizer
```

也可以不写属性，改在 `META-INF/spring.factories` 里登记这个类。

注意：

- `members.add("traceId", 值)` 传的是**固定值**，传 `Supplier`（如方法引用）才是每条日志重新取值。
- `TraceContext.traceId()` 的返回值：挂了 agent 且有活跃链路时是完整 traceId；挂了 agent 但没有链路是 `N/A`；agent 连不上 OAP 且 `agent.keep_tracing=false` 时是 `Ignored_Trace`；**没挂 agent 时是空字符串**。
- `TraceContext` 来自 `apm-toolkit-trace`，pom 里要保留这个依赖。

### 其他可调项：堆栈

```yaml
logging:
  structured:
    json:
      stacktrace:
        root: first            # first=根异常放最前，last=和 Java 默认一样
        max-length: 1024       # 堆栈字符串最大长度，超出截断（以 ... 结尾）
        max-throwable-depth: 20
        include-common-frames: false
        include-hashes: true
```

实测 `root: first` + `max-length: 300`：

```
"stack_trace":"java.lang.RuntimeException: root cause\n\t... 26 more\nWrapped by: java.lang.IllegalStateException: boom\n\tat ...Throwin..."
```

## 4. 本项目怎么开启

prod 用的是自己的 `logback-prod.xml`，内容复制自 Boot 的 `structured-console-appender.xml`，把 format 直接写成 `logstash`，所以不需要 `logging.structured.format.console`：

```xml
<appender name="CONSOLE" class="ch.qos.logback.core.ConsoleAppender">
    <filter class="ch.qos.logback.classic.filter.ThresholdFilter">
        <level>${CONSOLE_LOG_THRESHOLD}</level>
    </filter>
    <encoder class="org.springframework.boot.logging.logback.StructuredLogEncoder">
        <format>logstash</format>
        <charset>${CONSOLE_LOG_CHARSET}</charset>
    </encoder>
</appender>
```

`StructuredLogEncoder` 只有 `format` 和 `charset` 两个设置项，`format` 也可以写自定义 `StructuredLogFormatter` 的完整类名。

如果不想自己写 XML，也可以只在 `application-prod.yml` 里写 `logging.structured.format.console: logstash`，由 Boot 自带的默认配置生效。

`application-prod.yml`：

```yaml
logging:
  config: classpath:logback-prod.xml
  structured:
    json:
      customizer: com.xixi.log.boot.TraceIdJsonCustomizer
```

## 5. 没有验证的部分

- `ecs`、`gelf` 格式下字段的实际输出，以及 `traceId` 在其中的位置。
- 堆栈的 `include-hashes`、`max-throwable-depth` 等选项，只看过官方文档，没有实测。
- 异步 appender 场景：customizer 在格式化日志的线程里调用 `TraceContext.traceId()`，如果以后加了异步 appender，格式化可能发生在别的线程，需要重新验证 traceId 能否取到。
