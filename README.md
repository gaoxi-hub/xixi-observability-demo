# xixi-observability-demo

一个 Spring Boot 可观测性演示项目：用一个小应用把**日志、链路追踪、指标**三类数据完整地走一遍，并附带本地可运行的基础设施。

| 方向 | 做了什么 | 工具 |
|---|---|---|
| 链路追踪 | 挂 Java Agent，自动生成 traceId；线程池、定时任务里的 traceId 传递验证 | SkyWalking |
| 日志 | JSON 结构化输出，每条日志带 traceId；应用直发 Kafka；Logstash 写入 ES；Kibana 检索 | Logback、Kafka、Logstash、Elasticsearch、Kibana |
| 指标 | 暴露 Prometheus 指标，Grafana 面板展示 | Micrometer、Prometheus、Grafana |
| 工程基础 | 统一响应、全局异常处理、入参出参日志（含脱敏） | Spring MVC |

## 技术栈

Spring Boot 4.0.9、JDK 21、Maven（通过 `mvnw`，当前固定 Maven 3.9.16）、Lombok。

## 数据流

```
                       ┌─ stdout（JSON）
应用 ── 日志 ──────────┤
(带 SkyWalking Agent)  └─ Kafka ──→ Logstash ──→ Elasticsearch ──→ Kibana
   │
   ├── 链路 ──→ SkyWalking OAP ──→ SkyWalking UI
   │
   └── /actuator/prometheus ←── Prometheus ←── Grafana
```

日志里的 `traceId` 就是 SkyWalking 的 traceId，可以在 Kibana 里按它找到一次请求的所有日志，再到 SkyWalking 里看这条链路。

## 目录结构

```
.
├─ src/main/java/com/xixi
│   ├─ common        通用能力
│   │   ├─ result        Result（统一响应）、ResultCode
│   │   ├─ exception     BizException（业务异常）
│   │   ├─ trace         TraceIdUtils（取当前 traceId）
│   │   └─ web.advice    ResultResponseAdvice（自动包装返回值）、GlobalExceptionHandler（全局异常）
│   ├─ log           日志相关
│   │   ├─ filter        WebLogFilter（入参出参日志）、请求体缓存
│   │   ├─ mask          SensitiveMasker（日志脱敏）
│   │   ├─ boot          Boot 内置结构化日志的 traceId 字段
│   │   └─ logstash      第三方 logstash-logback-encoder 的 traceId 字段
│   ├─ config        线程池、定时任务配置
│   ├─ controller    TestController、DemoController（演示接口）
│   ├─ service       AsyncService
│   ├─ task          DemoScheduledTask
│   └─ dto
├─ src/main/resources
│   ├─ application.yml            公共配置（含 Actuator、Prometheus 指标）
│   ├─ application-<profile>.yml  各日志方案的配置
│   └─ logback-<name>.xml         各日志方案的 Logback 配置
├─ deploy                  基础设施，每个目录都有自己的 README 或 compose
│   ├─ skywalking          SkyWalking OAP + UI
│   ├─ kafka               Kafka + Kafka UI
│   ├─ elk                 Logstash（Elasticsearch、Kibana 可选）
│   ├─ monitor             Prometheus + Grafana
│   └─ sk-agent            SkyWalking Java Agent（不进 git，需要自己放）
└─ notes                   踩坑记录和方案对比
```

## 日志方案（用 profile 切换）

日志配置通过 `logging.config` 按 profile 指向不同的 Logback 文件。`application.yml` 里 `spring.profiles.default` 决定没指定 profile 时用哪个，当前是 **`kafka`**（该行的注释还写着 dev，以配置值为准）。

| profile | 输出 | 说明 |
|---|---|---|
| `dev`、`test` | 文本，带 `[TID:...]` | 本地调试看着方便 |
| `boot-logstash` | JSON | Spring Boot 3.4+ 内置的结构化日志（`logstash` 格式），不需要额外依赖 |
| `logstash` | JSON | 第三方 `logstash-logback-encoder` |
| `kafka` | JSON，同时输出 stdout 和 Kafka | 用 `logback-kafka-appender` 把日志直发 Kafka |

切换：`--spring.profiles.active=<profile>`。

JSON 日志里固定有 `@timestamp`、`message`、`level`、`logger_name`、`thread_name`、`traceId`，`kafka` 方案另外带 `service`、`host`。MDC 和 `addKeyValue` 的键值会作为顶层字段输出。

选哪套：本项目的需求用 Boot 内置的就够了；需要日志脱敏、直发 Logstash、Disruptor 异步 appender 等再考虑第三方库。对比见 `notes/` 里的方案对比。

## 入参出参日志、统一响应

- `WebLogFilter` 每个请求打两条日志：`[REQ]`（controller 执行前，含 query 和 JSON 请求体）、`[RESP]`（状态码、耗时、JSON 响应体），同时带结构化字段 `method`、`uri`、`status`、`costMs`。
- `password`、`token`、`secret`、`authorization` 等字段自动脱敏；超过 2000 字符截断；超过 64KB 的请求体、响应体只打印大小；`/actuator` 不处理。
- controller 直接返回业务对象，由 `ResultResponseAdvice` 包装成 `Result`：
  ```json
  {"code":200,"message":"success","data":"hello","traceId":"...","timestamp":1795941191065}
  ```
- `GlobalExceptionHandler`：`BizException` 返回 HTTP 200 加业务码；Spring MVC 自带的 4xx 保持原状态码；其他异常返回 HTTP 500，不暴露细节，堆栈只写日志。

## 线程池与 traceId

`ThreadPoolConfig` 里定义了两个线程池，用来对比 traceId 能不能传到异步线程：

| 线程池 | 传递方式 | 结果 |
|---|---|---|
| `asyncExecutor` | 靠 agent 插件 | `@Async` 能传；`CompletableFuture` 直接提交**传不过去**（日志里是 `N/A`） |
| `traceExecutor` | `TaskDecorator` 里用 `RunnableWrapper` 包装 | 都能传 |

定时任务（`@Scheduled`）每次执行会生成一条新的 traceId。

演示接口：

| 接口 | 作用 |
|---|---|
| `GET /test/log?s=` | 打各级别日志 |
| `GET /test/async?s=` | `@Async` 提交到 `asyncExecutor` |
| `GET /test/async-trace?s=` | `@Async` 提交到 `traceExecutor` |
| `GET /test/future?s=` | `CompletableFuture` 分别提交到两个线程池 |
| `POST /demo/echo` | 演示请求体脱敏（`password` 会被替换成 `******`） |
| `GET /demo/biz-error` | 业务异常 |
| `GET /demo/error` | 未预期的异常（HTTP 500） |

## 快速开始

### 1. 准备 SkyWalking Agent

`deploy/sk-agent/` 不进 git，需要自己下载 SkyWalking Java Agent，解压到这个目录，保证存在 `deploy/sk-agent/skywalking-agent.jar`。本项目试过 9.8.0（`deploy/sk-agent`）和 9.6.0（`~/env/skywalking-agent`）。

> `pom.xml` 里的 `skywalking.version`（`apm-toolkit-*` 依赖的版本）目前是 9.6.0，要和你实际使用的 agent 版本一致。

### 2. 启动基础设施

```bash
cd deploy/skywalking && docker compose up -d     # SkyWalking OAP（11800、12800）、UI（http://localhost:18081）。OAP 需要 Elasticsearch 做存储，见该目录 README
cd deploy/kafka      && docker compose -f compose.yaml up -d   # Kafka（9092）、Kafka UI（http://localhost:17000）
cd deploy/elk        && docker compose up -d     # Logstash，复用已有的 Elasticsearch（9200）、Kibana（http://localhost:5601）
cd deploy/monitor    && docker compose up -d     # Prometheus（http://localhost:9090）、Grafana（http://localhost:3000，admin / admin）
```

Elasticsearch 和 Kibana 默认**不在** `deploy/elk` 里起，用的是本机已有的实例；整套自己起的方式见 `deploy/elk/README.md`。

### 3. 启动应用

IDEA 里在 VM options 加：

```
-javaagent:/绝对路径/deploy/sk-agent/skywalking-agent.jar
-Dskywalking.agent.service_name=xixi-observability-demo
-Dskywalking.collector.backend_service=127.0.0.1:11800
```

或者打包后命令行启动：

```bash
./mvnw -DskipTests package
java -javaagent:deploy/sk-agent/skywalking-agent.jar \
     -Dskywalking.agent.service_name=xixi-observability-demo \
     -Dskywalking.collector.backend_service=127.0.0.1:11800 \
     -jar target/xixi-observability-demo-0.0.1-SNAPSHOT.jar --spring.profiles.active=kafka
```

`-javaagent` 必须写在 `-jar` 之前，写在后面会被忽略且不报错。不挂 agent 应用也能运行，`traceId` 字段会是空字符串。

### 4. 验证

```bash
curl "http://localhost:8080/test/async-trace?s=hello"
```

- **日志**：Kibana → Discover → 数据视图 `xixi-obs-demo-log-*`，用 KQL 搜 `traceId: "<完整 traceId>"`。
- **链路**：SkyWalking UI 的 Trace 页，用完整 traceId 查。
- **指标**：`http://localhost:8080/actuator/prometheus`；Grafana → Dashboards → Spring Boot → “Spring Boot 应用概览”。

## 效果截图

截图统一放在 `docs/images/` 下，按下面的文件名保存，README 里的图片就会自动显示。

### Kibana：按 traceId 检索日志

<!-- 截图建议：Discover 页，数据视图 xixi-obs-demo-log-*，搜索栏输入 traceId: "<完整 traceId>"，展开一条日志能看到 JSON 字段 -->

![Kibana 检索日志](docs/images/kibana-search-log.png)

### SkyWalking UI

<!-- 截图建议：Trace 页，用同一个 traceId 查询，展示 /test/async-trace 的链路（可以展开 span 详情） -->

![SkyWalking 调用链](docs/images/skywalking-overview.png)



### Grafana：应用监控面板

<!-- 截图建议：Dashboards → Spring Boot → “Spring Boot 应用概览”，先用脚本或 curl 打一批请求，让曲线有数据再截 -->

![Grafana 面板](docs/images/grafana-dashboard.png)

## 默认端口

| 服务 | 端口 |
|---|---|
| 应用 | 8080 |
| SkyWalking OAP 上报、查询 | 11800（gRPC）、12800 |
| SkyWalking UI | 18081 |
| Kafka、Kafka UI | 9092、17000 |
| Elasticsearch、Kibana | 9200、5601 |
| Logstash 监控 | 9600 |
| Prometheus、Grafana | 9090、3000 |

## 已知限制

- 所有基础设施都是**本机演示配置**：Elasticsearch 没开安全认证，Grafana 用默认账号密码。
- `logback-kafka-appender` 项目已归档，不再维护，目前和 Kafka 4.1.2、Logback 1.5 配合正常。
- 应用直发 Kafka 时，Kafka 不可用期间的日志只留在 stdout，不会补发；`max.block.ms` 设成了 0，启动阶段最前面的几条日志可能来不及发到 Kafka。
- 不要在 `KafkaAppender` 外面套 Logback 的 `AsyncAppender`，否则编码会在异步线程里做，traceId 会变成 `N/A`。
- Logstash 写 ES 的索引日期按 UTC 计算，北京时间 8 点以前的日志落在前一天的索引里。
- 这个项目目前**没有自动化测试**。

## 更多文档

- `deploy/skywalking/README.md`：SkyWalking 部署、Agent 配置、traceId 打进日志、线程池传递。
- `deploy/elk/README.md`：Logstash 管道、索引命名规则、验证方法。
- `deploy/monitor/README.md`：Prometheus、Grafana 部署，新增应用的方法。
- `notes/`：
  - `Spring Boot 结构化日志（logstash JSON）.md`
  - `结构化日志方案对比：Boot 内置 vs logstash-logback-encoder.md`
  - `应用直发 Kafka：logback-kafka-appender 方案与问题记录.md`
