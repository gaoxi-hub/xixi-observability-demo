# 结构化日志方案对比：Boot 内置 vs logstash-logback-encoder

## 1. 结论

**默认用 Spring Boot 3.4+ 内置的结构化日志。** 只有需要下面这些能力时，才引入 `logstash-logback-encoder`：

- 日志里自动脱敏（手机号、身份证、密码等）
- 应用直接用 TCP/UDP 把日志发给 Logstash，不走 stdout 采集
- 基于 Disruptor 的高吞吐异步 appender
- 日志里要输出嵌套的、自己定义结构的 JSON
- 代码里用 `StructuredArguments`（`kv("orderId", id)`）逐条日志附带结构化参数

本项目的需求是：K8s 里输出 stdout JSON，带 traceId，几个固定字段。Boot 内置全部满足，所以建议用内置方案。第三方方案在项目里保留了一套可运行的配置，用来对照。

## 2. 两者的关系

- `logstash-logback-encoder`（包名 `net.logstash.logback`）是社区库，只支持 Logback，在 Boot 3.4 之前是输出 JSON 日志的主流选择。
- Boot 3.4 内置的结构化日志是 Spring 团队自己实现的（基于 Boot 的 `JsonWriter`），**不依赖**这个库。内置的 `logstash` 格式只是模仿它的默认字段名，所以输出几乎一样。
- 两者互不依赖，可以同时在 classpath 上。同一个 appender 只能选一个 encoder。

## 3. 对比

| 维度 | Boot 内置 | logstash-logback-encoder |
|---|---|---|
| 额外依赖 | 无 | 需要加依赖。9.0 基于 Jackson 3，只配 Boot 4；Boot 3.x 要用 8.x |
| 日志框架 | Logback、Log4j2 | 只有 Logback |
| 主要配置方式 | `application.yml` 属性 | Logback XML |
| 输出格式 | `logstash`、`ecs`、`gelf` | 自己的 JSON 结构（默认字段和 `logstash` 格式一致） |
| 固定字段 | 属性 `logging.structured.json.add.xxx` | XML 的 `<customFields>` |
| 动态字段（如 traceId） | 实现 `StructuredLoggingJsonMembersCustomizer`，属性里指定类名 | 自定义 `JsonProvider`，或用 pattern provider |
| 字段改名、过滤 | 属性 `rename`、`include`、`exclude` | XML 的 `<fieldNames>` 等 |
| 堆栈处理 | 属性：`root`、`max-length`、`max-throwable-depth`、`include-common-frames` | `ShortenedThrowableConverter`：根异常置前、限深度、按正则排除栈帧、类名缩写 |
| 数据脱敏 | 没有内置机制 | 有 `MaskingJsonGeneratorDecorator` |
| 异步输出 | 用 Logback 自带的 `AsyncAppender` | 另有 Disruptor 异步 appender |
| 直接发送 | 只输出到 console 或文件 | 有 TCP、UDP appender |
| 升级风险 | 跟着 Boot 走，无兼容问题 | 要和 Boot 管理的 Logback、Jackson 版本配套 |

升级风险的例子：Logback 1.5.13 起内部有不兼容改动，导致 `logstash-logback-encoder` 的 `%property{key}` pattern 失效（[issue #1060](https://github.com/logfellow/logstash-logback-encoder/issues/1060)）。Boot 内置方案没有这类问题，因为 Boot 和它用的 Logback 是同一个团队测试的。

## 4. 本项目里的两套实现

两套都挂了 SkyWalking，traceId 由 Java 类提供，**XML 里不写 traceId**。

### 4.1 Boot 内置：profile `boot-logstash`

| 文件 | 作用 |
|---|---|
| `application-boot-logstash.yml` | `logging.config` 指向下面的 XML；`logging.structured.json.customizer` 指定 customizer 类 |
| `logback-boot-logstash.xml` | `StructuredLogEncoder`，`<format>logstash</format>` |
| `log/boot/TraceIdJsonCustomizer.java` | 实现 `StructuredLoggingJsonMembersCustomizer`，`members.add("traceId", TraceContext::traceId)` |

### 4.2 第三方：profile `logstash`

| 文件 | 作用 |
|---|---|
| `application-logstash.yml` | `logging.config` 指向下面的 XML |
| `logback-logstash.xml` | `TraceIdLogstashEncoder`；`customFields` 加 `service`；`ShortenedThrowableConverter` 处理堆栈 |
| `log/logstash/TraceIdJsonProvider.java` | 继承 `AbstractFieldJsonProvider`，每条日志调用 `TraceContext.traceId()` 写字段 |
| `log/logstash/TraceIdLogstashEncoder.java` | 继承 `LogstashEncoder`，构造时 `addProvider(new TraceIdJsonProvider())` |
| `pom.xml` | `net.logstash.logback:logstash-logback-encoder:9.0` |

启动时加 `--spring.profiles.active=boot-logstash` 或 `--spring.profiles.active=logstash` 切换。

### 4.3 为什么不能用 `@Configuration`

Logback 在 Spring 容器启动之前就初始化了，Spring 的 `@Configuration`、`@Bean` 来不及生效。两套实现里的 Java 类都是普通类，由 Logback 或 Boot 按类名实例化。

## 5. 实测对比

| 场景 | Boot 内置 | 第三方 |
|---|---|---|
| 字段 | `@timestamp`、`@version`、`message`、`logger_name`、`thread_name`、`level`、`level_value` | 与左边相同 |
| 额外字段 | 靠属性 `add` 或 customizer，`traceId` 由 customizer 加 | `service` 靠 `customFields`，`traceId` 由 provider 加 |
| MDC、`addKeyValue`、Marker（`tags`） | 都作为字段输出 | 都作为字段输出 |
| 堆栈 | 单字段 `stack_trace`，换行转义，整条日志仍是一行；`root: first` 可置前 | 单字段 `stack_trace`；配置后根异常在最前，并可按正则排除栈帧 |
| 不挂 agent 时 `traceId` | `""` | `""` |
| 挂 agent，无链路时 `traceId` | `N/A` | `N/A` |
| 挂 agent，有链路时 `traceId` | 完整 traceId | 完整 traceId |

两种方式的 `traceId` 取值行为一致，因为都是调用同一个 `TraceContext.traceId()`。

## 6. 踩过的坑

- **XML 注释里不能有两个连续的减号**，否则 Logback 解析失败，应用启动时没有日志输出。
- **`LogstashEncoder` 默认会把 Logback 上下文属性输出成字段**。用 `<springProperty scope="context">` 读进来的值（比如应用名）会多出一个同名字段，用 `<includeContext>false</includeContext>` 关掉。
- **SkyWalking 的 `%tid` 带 `TID:` 前缀**：有链路时是 `TID:xxx`，没挂 agent 时是 `TID: N/A`。如果用 pattern provider 取值，需要 `%replace(%tid){'^TID: ?', ''}` 去掉前缀。改成 Java 里直接调 `TraceContext.traceId()` 就没有这个问题。
- **`StructuredLoggingJsonMembersCustomizer` 的类名要写完整类名**，移动或改包名后要同步改 `application-*.yml`，否则应用启动失败，报 `ClassNotFoundException`。
- **SkyWalking agent 连不上 OAP 时**，默认 `agent.keep_tracing=false`，所有请求的 `traceId` 都是 `Ignored_Trace`。本地没起 OAP 想看真实 traceId，加 `-Dskywalking.agent.keep_tracing=true`。

## 7. 没有验证的部分

- 第三方库的脱敏、Disruptor 异步 appender、TCP/UDP appender：我只在 jar 里确认了对应的类存在，没有实际配置运行过。
- 第三方库和 Boot 内置方案在**异步 appender** 下 traceId 能不能取到：两个自定义类都在格式化日志的线程里调用 `TraceContext.traceId()`，如果以后加异步 appender，格式化可能发生在别的线程，需要重新验证。
- Boot 内置方案没有内置脱敏：这是我没有在官方文档里找到相关机制，不等于绝对没有。
- `ecs`、`gelf` 格式下 `traceId` 的位置，没有测试。
