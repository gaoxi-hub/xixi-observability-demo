# SkyWalking说明文档

## 官方部署

> http://github.com/apache/skywalking/blob/master/docker/docker-compose.yml

```yaml
services:
  elasticsearch:
    profiles:
      - "elasticsearch"
    image: ${ELASTICSEARCH_IMAGE:-docker.elastic.co/elasticsearch/elasticsearch-oss:7.4.2}
    container_name: elasticsearch
    ports:
      - "9200:9200"
    networks:
      - demo
    healthcheck:
      test: [ "CMD-SHELL", "curl --silent --fail localhost:9200/_cluster/health || exit 1" ]
      interval: 30s
      timeout: 10s
      retries: 3
      start_period: 10s
    environment:
      - discovery.type=single-node
      - bootstrap.memory_lock=true
      - "ES_JAVA_OPTS=-Xms512m -Xmx512m"
    ulimits:
      memlock:
        soft: -1
        hard: -1

  banyandb:
    profiles:
      - "banyandb"
    image: ${BANYANDB_IMAGE}
    container_name: banyandb
    networks:
      - demo
    expose:
      - 17912
    ports:
      - 17913:17913
    command: standalone --stream-root-path /tmp/stream-data --measure-root-path /tmp/measure-data
    healthcheck:
      test: [ "CMD", "sh", "-c", "nc -nz 127.0.0.1 17912" ]
      interval: 5s
      timeout: 60s
      retries: 120

  oap-base: &oap-base
    profiles: [ "none" ]
    image: ${OAP_IMAGE:-ghcr.io/apache/skywalking/oap:latest}
    ports:
      - "11800:11800"
      - "12800:12800"
      - "17128:17128"
    networks:
      - demo
    healthcheck:
      # The OAP image (eclipse-temurin JRE) ships bash but no curl/wget/nc,
      # so probe the query port with bash's built-in /dev/tcp instead.
      test: [ "CMD", "bash", "-c", "cat < /dev/null > /dev/tcp/127.0.0.1/12800" ]
      interval: 15s
      timeout: 10s
      retries: 10
      # OAP can take 60-120s to boot (BanyanDB schema install); don't count
      # failures against the retry budget during that window.
      start_period: 90s
    environment: &oap-env
      SW_HEALTH_CHECKER: default
      SW_TELEMETRY: prometheus
      JAVA_OPTS: "-Xms2048m -Xmx2048m"

  oap-es:
    <<: *oap-base
    profiles:
      - "elasticsearch"
    container_name: oap
    depends_on:
      elasticsearch:
        condition: service_healthy
    environment:
      <<: *oap-env
      SW_STORAGE: elasticsearch
      SW_STORAGE_ES_CLUSTER_NODES: elasticsearch:9200

  oap-bdb:
    <<: *oap-base
    profiles:
      - "banyandb"
    container_name: oap
    depends_on:
      banyandb:
        condition: service_healthy
    environment:
      <<: *oap-env
      SW_STORAGE: banyandb
      SW_STORAGE_BANYANDB_TARGETS: banyandb:17912

  # SkyWalking Horizon UI — official web UI as of 10.5.0.
  # Source: https://github.com/apache/skywalking-horizon-ui
  # Talks to OAP via the public GraphQL/REST port (12800) and to admin-server
  # for write APIs (UI templates, runtime-rule, dsl-debugging, status, inspect).
  ui:
    image: ${UI_IMAGE:-ghcr.io/apache/skywalking-horizon-ui:latest}
    container_name: ui
    ports:
      # Horizon listens on 8081 inside the container (HORIZON_SERVER_PORT).
      - "8080:8081"
    networks:
      - demo
    volumes:
      # Backend URLs (OAP query/admin/zipkin) and login users come ONLY from
      # this file; there are no env vars for them. The image's HORIZON_CONFIG
      # default points here.
      - ./horizon.yaml:/app/horizon.yaml:ro

networks:
  demo:
```
## 部署说明
* skywalking-oap-server:11.1.0
* skywalking-ui:horizon-1.1.0
* ES：单独部署

### horizon.yaml
1. 密码的生成
```
brew install argon2
echo -n '你的新密码' | argon2 somesalt -id -e
```


## Java应用如何配置

应用侧要做的事只有一件：**把数据送到 OAP 的 11800（gRPC）**。
不要写成 12800 —— 那是 UI 用的 HTTP 查询口，这是接入失败最常见的原因。

当前环境约定：

| 项 | 值 |
|---|---|
| OAP 上报地址 | `127.0.0.1:11800`（gRPC） |
| OAP 查询地址 | `127.0.0.1:12800`（UI 用，应用不需要） |
| Agent 目录 | `~/env/skywalking-agent`（9.6.0） |
| 存储 | 宿主机 Elasticsearch 8.13.4，`http://127.0.0.1:9200`，未开鉴权（已验证可直连） |
| 应用 | Spring Boot 4.0.9 / JDK 21，`xixi-observability-demo` |
| UI | http://localhost:18081 |

### 方式一：SkyWalking Java Agent（推荐）

无代码侵入，通过字节码增强采集，能出服务拓扑、调用链、慢 SQL、JVM 指标。

#### 1. 本地 IDEA 运行

Run/Debug Configurations → Modify options → Add VM options：

```
-javaagent:/Users/xixi/Desktop/个人项目/xixi-observability-demo/deploy/sk-agent/skywalking-agent.jar
-Dskywalking.agent.service_name=xixi::xixi-observability-demo
-Dskywalking.collector.backend_service=127.0.0.1:11800
```

`-javaagent` 必须排在所有 `-jar` 之前，否则会被 JVM 忽略且**不会报错**。

#### 2. 打包运行

```bash
./mvnw -DskipTests package

java -javaagent:$HOME/env/skywalking-agent/skywalking-agent.jar \
     -Dskywalking.agent.service_name=xixi-observability-demo \
     -Dskywalking.collector.backend_service=127.0.0.1:11800 \
     -jar target/xixi-observability-demo-0.0.1-SNAPSHOT.jar
```

#### 3. 环境变量方式（容器 / CI 更常用）

等价配置，二选一即可，环境变量优先级更高：

| 环境变量 | 配置项 | 说明 |
|---|---|---|
| `SW_AGENT_NAME` | `agent.service_name` | UI 上显示的服务名，**不设会变成 `Your_ApplicationName`** |
| `SW_AGENT_COLLECTOR_BACKEND_SERVICES` | `collector.backend_service` | OAP 地址，默认 `127.0.0.1:11800` |
| `SW_AGENT_INSTANCE_NAME` | `agent.instance_name` | 实例名，多副本部署时区分节点 |
| `SW_AGENT_SAMPLE` | `agent.sample_n_per_3_secs` | 采样：每 3 秒最多几条，**默认 1**，`-1` 为全量 |
| `SW_AGENT_NAMESPACE` | `agent.namespace` | 环境隔离（dev/test/prod），UI 里按 namespace 过滤 |

> 默认采样 `1` 意味着每 3 秒只留一条链路。演示时觉得"数据怎么这么少"，先改这个：`-Dskywalking.agent.sample_n_per_3_secs=-1`。

#### 4. 把 traceId 打进业务日志

`TestController` 里那几个 `log.info/warn/error` 原本没有链路 ID，日志和链路对不上。**本项目已落地**，实际配置见下。

**① pom.xml 加依赖**（`apm-toolkit-logback-1.x` 不在 agent 的 `optional-plugins` 里，需要单独引，版本必须与 agent 保持一致）：

```xml
<properties>
    <skywalking.version>9.6.0</skywalking.version>
</properties>

<dependency>
    <groupId>org.apache.skywalking</groupId>
    <artifactId>apm-toolkit-logback-1.x</artifactId>
    <version>${skywalking.version}</version>
</dependency>
```

这个 jar 的 `logback-classic` / `logstash-logback-encoder` 都是 `provided` 作用域，不会和 Boot 自带的 logback 1.5.x 冲突，不需要 exclude。

**② `src/main/resources/logback-spring.xml`**：

```xml
<?xml version="1.0" encoding="UTF-8"?>
<configuration>
    <!-- 提供 clr / esb 等 conversionRule 和 CONSOLE_LOG_CHARSET -->
    <include resource="org/springframework/boot/logging/logback/defaults.xml"/>

    <!-- Boot 默认 pattern，在线程名之后插入 [%tid] -->
    <property name="SKYWALKING_CONSOLE_LOG_PATTERN"
              value="%clr(%d{${LOG_DATEFORMAT_PATTERN:-yyyy-MM-dd'T'HH:mm:ss.SSSXXX}}){faint} %clr(${LOG_LEVEL_PATTERN:-%5p}){} %clr(${PID:-}){magenta} %clr(--- %esb(){APPLICATION_NAME}%esb{APPLICATION_GROUP}[%15.15t] ${LOG_CORRELATION_PATTERN:-}){faint}%clr([%tid]){magenta} %clr(%-40.40logger{39}){cyan} %clr(:){faint} %m%n${LOG_EXCEPTION_CONVERSION_WORD:-%wEx}"/>

    <appender name="CONSOLE" class="ch.qos.logback.core.ConsoleAppender">
        <filter class="ch.qos.logback.classic.filter.ThresholdFilter">
            <level>${CONSOLE_LOG_THRESHOLD}</level>
        </filter>
        <encoder class="ch.qos.logback.core.encoder.LayoutWrappingEncoder">
            <layout class="org.apache.skywalking.apm.toolkit.log.logback.v1.x.TraceIdPatternLogbackLayout">
                <pattern>${SKYWALKING_CONSOLE_LOG_PATTERN}</pattern>
            </layout>
            <charset>${CONSOLE_LOG_CHARSET}</charset>
        </encoder>
    </appender>

    <root level="INFO">
        <appender-ref ref="CONSOLE"/>
    </root>
</configuration>
```

三个容易踩的点：

1. **必须是 `LayoutWrappingEncoder`，不能直接写 `<encoder><pattern>`**。`PatternLayoutEncoder` 内部自己 new 了 `PatternLayout`，没有替换入口；只有包一层 `LayoutWrappingEncoder` 才能把 layout 换成 `TraceIdPatternLogbackLayout`。
2. **`defaults.xml` 的 include 不能删**。它注册了 `clr`/`esb`/`wex`/`wEx` 四个转换符，也定义了 `CONSOLE_LOG_CHARSET`。删掉会报 `no conversion class registered for conversion word [clr]`。
3. **`%tid` 要放在有 active span 的线程里才有值**。启动阶段（main 线程）没有 trace，输出 `[TID:N/A]`，这是正常的。

生效范围说明：因为 pattern 用了独立属性名、不再引用 `${CONSOLE_LOG_PATTERN}`，`application.yml` 里的 `logging.pattern.console` 对这个 appender **不再生效**。要改格式只能改这里的 xml。

**③ 实测结果**（挂 agent 后请求 `GET /test/log?s=hello`）：

```
2026-11-19T20:50:50.919+08:00  INFO 57808 --- [xixi-observability-demo] [io-18098-exec-1] [TID:e872608a1c9646e88557db85766d94a5.59.17950926508820001] com.xixi.controller.TestController : 2-INFO
```

`[TID:...]` 里的整串就是 traceId，格式是 `实例UUID.线程ID.时间戳序号`。**第一段是 agent 实例的 UUID，同一次启动内所有请求都一样，不能单独拿来搜**。在 OAP UI 的 Trace 页要用**完整字符串**查。

agent 分发里 `activations/apm-toolkit-logback-1.x-activation-9.6.0.jar` 默认已存在，不需要额外拷贝；**没有它，`%tid` 永远是 `N/A`**，因为 toolkit 的 `TraceContext` 需要 agent 侧注入实现。

如果还想把业务日志**上报到 OAP**（在 UI 里直接查日志），那属于另一件事：需要日志 reporter，走 agent 的 `plugin.toolkit.log.grpc.reporter.*` 配置，当前 9.6.0 的 `optional-reporter-plugins` 里只有 Kafka 版本，默认不开启。

#### 5. 哪些场景要加依赖：`apm-toolkit-logback-1.x` 与 `apm-toolkit-trace`

链路本身（Spring MVC、HTTP、Kafka 等）由 **agent 自动埋点**，应用代码和 pom 都不用动。toolkit 依赖只解决"应用代码或日志配置要引用 SkyWalking 的类"这件事。

| 需求 | 需要的依赖 | 说明 |
|---|---|---|
| Spring MVC / Tomcat / HTTP 自动出链路 | 不需要 | 由 agent 的 `plugins/` 目录提供，如 `apm-springmvc-annotation-*`、`apm-tomcat-plugin` |
| Kafka 生产 / 消费自动出链路 | 不需要 | 由 `apm-kafka-plugin`、`apm-spring-kafka-2.x-plugin` 提供，消费端日志同样能带 traceId |
| 日志里打印 `%tid` | `apm-toolkit-logback-1.x` | `logback-spring.xml` 里按类名引用了 `TraceIdPatternLogbackLayout`，类路径上没有会启动失败。本项目已引入 |
| 代码里读 traceId：`TraceContext.traceId()` | `apm-toolkit-trace` | 例如把 traceId 写进响应头或返回体 |
| 给方法加 span：`@Trace`；打标签：`@Tag`、`ActiveSpan.tag(...)` | `apm-toolkit-trace` | 用于自定义 span 和业务标签 |

要点：

1. **日志里打 `%tid` 不需要 `apm-toolkit-trace`**，只要 `apm-toolkit-logback-1.x`。
2. **Kafka 消费不需要任何依赖**，由 agent 插件处理。只有在 Kafka 消费代码里手动调用 `TraceContext`、`@Trace` 等 API 时，才需要 `apm-toolkit-trace`。
3. toolkit 依赖只是编译期 API，运行时的实现靠 agent 注入。**没挂 agent 时**，`TraceContext.traceId()` 返回空值或 `Ignored_Trace`，`%tid` 为空，业务不受影响。
4. 注解和 API 要生效，agent 的 `activations/` 目录里必须有对应的 `apm-toolkit-*-activation-*.jar`（`logback` 对应 `apm-toolkit-logback-1.x-activation`，`trace` 对应 `apm-toolkit-trace-activation`）。
5. toolkit 依赖的版本必须和实际挂载的 agent 版本一致。仓库自带的 `deploy/sk-agent` 是 9.8.0，而 pom 里 `skywalking.version` 目前是 9.6.0，按哪个 agent 运行就改成哪个版本。

需要在代码里使用时再加，版本沿用 `${skywalking.version}`：

```xml
<dependency>
    <groupId>org.apache.skywalking</groupId>
    <artifactId>apm-toolkit-trace</artifactId>
    <version>${skywalking.version}</version>
</dependency>
```

##### 线程池里传递 traceId

本项目 `ThreadPoolConfig` 里有两个线程池，`TestController` 对应两个接口：

| 线程池 | 接口 | 传递方式 |
|---|---|---|
| `asyncExecutor`（前缀 `async-`） | `/test/async` | 不写任何代码，靠 agent 插件自动传递 |
| `traceExecutor`（前缀 `trace-`） | `/test/async-trace` | `TaskDecorator` 里用 `RunnableWrapper.of(...)` 显式包装，需要 `apm-toolkit-trace` |
| 两个都用，`CompletableFuture.runAsync(..., executor)` | `/test/future` | 见下面的实测：`asyncExecutor` 传不过去，`traceExecutor` 可以 |

`/test/future` 实测（`deploy/sk-agent` 9.8.0，默认插件）：

```
[io-18098-exec-3] [TID:dd90c05f...77ff.61.1795...] controller before future
[        async-1] [TID:N/A]                         future on asyncExecutor, traceId=N/A
[        trace-1] [TID:dd90c05f...77ff.61.1795...] future on traceExecutor, traceId=dd90c05f...77ff.61.1795...
```

`@Async` 能自动传，是因为 `apm-spring-async-annotation-plugin` 拦截的是 `@Async` 注解的调用。`CompletableFuture` 直接提交到同一个线程池不经过它，所以 `asyncExecutor` 里是 `N/A`。

`asyncExecutor` 能自动传递，靠的是 `plugins/apm-spring-async-annotation-plugin`（官方支持列表：Spring @Async）。它在 9.6.0（`~/env/skywalking-agent`）和 9.8.0（`deploy/sk-agent`）的 `plugins/` 目录里都存在；9.5.0 的官方支持列表里也有 Spring @Async，我没有实际装过 9.5.0 验证。

`bootstrap-plugins/` 里的 `apm-jdk-threadpool-plugin`、`apm-jdk-threading-plugin` 等是**可选插件，默认不生效**。官方文档要求把 jar 拷到 `plugins/` 才会加载。当前 `deploy/sk-agent/plugins/` 里没有它们，`logs/skywalking-api.log` 里也没有加载记录。所以直接用 `Executors.newFixedThreadPool()` 提交任务（不经过 `@Async`）时，默认**不会**自动传递 traceId，需要拷贝这个插件，或用 `RunnableWrapper` 手动包装。

**对照实测**（把 `apm-spring-async-annotation-plugin`、`apm-spring-concurrent-util-4.x-plugin` 和 `apm-jdk-threadpool-plugin` 从 agent 副本里删掉后，各请求一次。起作用的是前两个里的 `@Async` 插件，`jdk-threadpool` 本来就没加载）：

```
[        async-1] [TID:N/A]                                              AsyncService : async start, s=plain
[        trace-1] [TID:4a26866e...0eab.61.17956198793860001]            AsyncService : trace async start, s=wrapped
```

没有插件时，`asyncExecutor` 里的日志 `TID` 变成 `N/A`，链路也在异步线程断开。`traceExecutor` 不依赖这些插件，`TID` 和请求线程一致。

怎么选：
- 用 Spring `@Async`，agent 的 `plugins/` 里带着 `apm-spring-async-annotation-plugin`：不用写代码。
- 直接用 JDK 线程池、自定义线程池、`new Thread`、插件没覆盖到的框架，或者不想依赖 agent 插件：用 `RunnableWrapper`、`CallableWrapper`、`SupplierWrapper` 手动包装，或者把 `bootstrap-plugins/` 里对应的 jar 拷到 `plugins/`（拷贝后的效果我没验证过）。

#### 6. 容器内运行

Agent 是 JVM 参数，必须和 jar 一起打包进镜像：

```dockerfile
FROM eclipse-temurin:21-jre
WORKDIR /app

# 前提：agent 目录要先复制到构建上下文（放到 deploy/docker/ 下即可）
COPY skywalking-agent/ /skywalking-agent/
COPY target/xixi-observability-demo-0.0.1-SNAPSHOT.jar app.jar

ENV SW_AGENT_NAME=xixi-observability-demo \
    SW_AGENT_COLLECTOR_BACKEND_SERVICES=host.docker.internal:11800

ENTRYPOINT ["java", \
  "-javaagent:/skywalking-agent/skywalking-agent.jar", \
  "-jar", "/app/app.jar"]
```

agent 目录约 40MB，不要每次构建都从网络拉，直接在 `.dockerignore` 里排除 `target` 之外的东西、把 agent 放构建上下文即可。

**注意地址写法**：容器里的 `127.0.0.1` 是容器自己。应用容器要连宿主机的 OAP，得用 `host.docker.internal:11800`（并加 `extra_hosts: host.docker.internal:host-gateway`，Docker Desktop 可省略）；如果应用和 OAP 在同一个 compose 网络里，用 `oap:11800`。

#### 7. 验证接入成功

先确认后端已就绪（当前只起了 ES + Kibana，OAP 还没起来）：

```bash
cd deploy/skywalking
docker compose up -d          # OAP + Horizon UI
docker compose ps             # 等 oap 变成 healthy，首次启动约 1-2 分钟
```

然后：

```bash
# 1. OAP 上报口是否可达
nc -zv 127.0.0.1 11800

# 2. 启动后看 agent 自己的日志
tail -f ~/env/skywalking-agent/logs/skywalking-api.log
#    出现 connected / Boot service ... 即注册成功

# 3. 打一次流量
curl "http://localhost:8080/test/log?s=hello"

# 4. UI 上看服务列表里是否出现 xixi-observability-demo
open http://localhost:18081
```

UI 里能看到服务但看不到调用链，通常是采样（`sample_n_per_3_secs`）或没走 HTTP 入口导致的。

### 方式二：OTLP（不装 SkyWalking Agent 的备选）

如果不想挂 `-javaagent`，也可以走 OpenTelemetry 通道：

- **OTel Java Agent**：`-javaagent:opentelemetry-javaagent.jar`，加 `OTEL_EXPORTER_OTLP_ENDPOINT=http://127.0.0.1:11800`、`OTEL_SERVICE_NAME=xixi-observability-demo`
- **纯 Micrometer**：pom 里加 `micrometer-registry-otlp`，配 `management.otlp.metrics.export.url=http://127.0.0.1:11800/v1/metrics`

代价是能力弱一档：只有指标/Trace，没有 SkyWalking 自己的服务依赖拓扑和组件级插件（Redis/MySQL 等）。
而且 OAP 需要在启动参数里显式开启 OTLP receiver，默认不一定开。

> 两种方式**不要同时上**，否则同一条流量会被重复采集。

### 与现有 Prometheus 链路的关系

pom 里已经有 `micrometer-registry-prometheus`，`/actuator/prometheus` 是给 Prometheus **拉取**用的，和 SkyWalking **推送**是两条独立链路，可以并存。
不要指望 Prometheus 的数据能自动出现在 SkyWalking UI 里 —— 两边存储和模型都不一样。

---

### 待核对项

- 本文「部署说明」写的版本是 `skywalking-oap-server:11.1.0` / `ui:horizon-1.1.0`，但 `docker-compose.yml` 实际用的是 `10.4.0` / `horizon-0.7.0`，以 compose 为准，建议统一。
- `docker-compose.yml` 里 ui 的 `- ./:/data` 会把整个项目目录挂进 UI 容器，看起来是调试遗留，确认无用后可删。
- agent 9.6.0 与 OAP 10.4.0 是两条独立版本线（agent 的包名就是 `apache-skywalking-java-agent-9.6.0.tgz`），属于正常搭配；若服务注册不上，优先看 `~/env/skywalking-agent/logs/skywalking-api.log` 里的协议报错。





