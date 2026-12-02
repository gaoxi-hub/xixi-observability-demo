# 应用直发 Kafka：logback-kafka-appender 方案与问题记录

> 环境：Spring Boot 4.0.9、Logback 1.5.x、`logback-kafka-appender` 0.2.0-RC2、`kafka-clients` 4.1.2（由 Boot 管理）、本机 Kafka（apache/kafka 3.9.2）。
> 文中的数据都是本项目实际运行得到的结果，没有验证的部分在第 8 节列出。

## 1. 方案

应用不经过采集器，用 Logback 的 `KafkaAppender` 把 JSON 日志直接发到 Kafka。同时保留 stdout 输出，Kafka 出问题时 stdout 里仍然有完整日志。

```
业务线程调用 log.info(...)
  ├─ CONSOLE appender → stdout（JSON）
  └─ KAFKA appender   → 编码成 JSON → producer.send()（不等结果）→ Kafka producer 后台线程 → Kafka
```

下游还需要消费者把 Kafka 里的日志写进 Elasticsearch（Logstash、Vector 或 Kafka Connect），这一段目前还没做。

## 2. 文件清单

| 文件 | 作用 |
|---|---|
| `pom.xml` | 依赖 `logback-kafka-appender:0.2.0-RC2` 和 `kafka-clients`（版本由 Boot 管理，不写版本号） |
| `application-kafka.yml` | `logging.config` 指向 `logback-kafka.xml`；`app.logging.kafka.bootstrap-servers`、`app.logging.kafka.topic` 两个自定义属性 |
| `logback-kafka.xml` | CONSOLE 和 KAFKA 两个 appender，以及 `org.apache.kafka` 的 logger |
| `log/logstash/TraceIdLogstashEncoder.java` | 两个 appender 共用的 JSON 编码器，带 traceId |

启动方式：`--spring.profiles.active=kafka`。

环境变量：`KAFKA_BOOTSTRAP_SERVERS`（默认 `localhost:9092`）、`LOG_KAFKA_TOPIC`（默认见 `application-kafka.yml`）。

## 3. 关键配置

```xml
<appender name="KAFKA" class="com.github.danielwegener.logback.kafka.KafkaAppender">
    <encoder class="com.xixi.log.logstash.TraceIdLogstashEncoder">
        <includeContext>false</includeContext>
        <customFields>{"service":"${APP_NAME}","host":"${HOSTNAME:-unknown}"}</customFields>
        ...
    </encoder>
    <topic>${KAFKA_TOPIC}</topic>
    <keyingStrategy class="...keying.HostNameKeyingStrategy"/>
    <deliveryStrategy class="...delivery.AsynchronousDeliveryStrategy"/>
    <producerConfig>bootstrap.servers=${KAFKA_BOOTSTRAP_SERVERS}</producerConfig>
    <producerConfig>acks=1</producerConfig>
    <producerConfig>linger.ms=100</producerConfig>
    <producerConfig>max.block.ms=0</producerConfig>
    <producerConfig>delivery.timeout.ms=10000</producerConfig>
    <producerConfig>request.timeout.ms=5000</producerConfig>
</appender>

<logger name="org.apache.kafka" level="WARN" additivity="false">
    <appender-ref ref="CONSOLE"/>
</logger>
```

| 配置 | 作用 |
|---|---|
| `HostNameKeyingStrategy` | 用主机名做消息 key。K8s 里主机名就是 Pod 名，同一个 Pod 的日志落在同一个分区，顺序有保证 |
| `AsynchronousDeliveryStrategy` | 异步发送，不等 broker 确认 |
| `acks=1` | 日志场景只要求 leader 确认 |
| `linger.ms=100` | 攒 100ms 批量发送 |
| `max.block.ms=0` | `send()` 拿不到元数据或缓冲区满时不阻塞，见第 5 节 |
| `delivery.timeout.ms=10000` | 记录发送超过 10 秒仍未成功就放弃 |
| `compression.type` | 当前被注释掉了（没有压缩）。需要时可以打开 `lz4` |
| `host` 字段 | 取环境变量 `HOSTNAME`，K8s 里是 Pod 名；本机没有导出这个变量时是 `unknown` |

## 4. 它是不是异步的

**编码是同步的，发送是异步的，业务线程不等 Kafka 的发送结果。**

| 步骤 | 在哪个线程 | 是否阻塞业务线程 |
|---|---|---|
| 把日志编码成 JSON（含 traceId） | **业务线程** | 是，每条不到 1ms |
| 调用 `producer.send(record, callback)` | **业务线程** | 拿不到元数据或缓冲区满时，最长阻塞 `max.block.ms`；现在是 0，基本不阻塞 |
| 真正的网络发送、失败回调 | Kafka producer 的后台线程 | 否 |

编码在业务线程里做，所以 `TraceContext.traceId()` 取到的是当前请求的 traceId。实测 Kafka 里的消息，来自请求线程、`trace-` 线程池、定时任务线程的，都带着各自真实的 traceId。

## 5. 问题记录

### 5.1 Kafka 不可用时业务线程被拖慢

现象：Kafka 停止后，接口耗时增加。

原因：`send()` 在 producer 没有元数据时要等待，最长等 `max.block.ms`，每条日志都会等一次。

实测（`/test/log` 每次请求打 3 条日志，Kafka 已停止）：

| `max.block.ms` | 每个请求耗时 | 应用启动耗时 |
|---|---|---|
| 1000 | 约 3 秒 | 约 9 秒（Kafka 一直不可达时） |
| 100 | 约 0.3 秒 | 正常 |
| **0（当前值）** | **2 到 5 毫秒** | 正常 |

先让 Kafka 正常运行、之后再停掉 Kafka，结果和一开始就连不上 Kafka 是一样的，每条日志仍然阻塞 `max.block.ms`。

取 0 的代价：producer 还没拿到元数据时发出的日志会丢。实测是启动阶段最前面的 2 条（`Starting ...`、`The following 1 profile is active`）。这些日志仍然在 stdout 里。Kafka 不可用期间的日志同样只在 stdout 里。

### 5.2 Kafka 不可用时持续刷连接失败的日志

现象：stdout 里不断出现 `Connection to node -1 ... could not be established`、`Bootstrap broker ... disconnected`。

原因：这些是 Kafka 客户端后台线程（`NetworkClient`）在重连时打的 WARN，不是 appender 的错误。因为 `org.apache.kafka` 的 logger 输出到 stdout 且级别是 WARN，所以会刷屏。实测约 25 秒内 51 条。

可选处理（目前没有改）：
- 把 `org.apache.kafka.clients.NetworkClient` 的级别调到 `ERROR`。
- 调大 `reconnect.backoff.max.ms`，降低重连频率。

### 5.3 Kafka 客户端日志递归进 Kafka appender

`org.apache.kafka` 自己也会打日志（比如创建 producer 时打印配置）。如果这些日志又进了 Kafka appender，会递归创建 producer，最终 `StackOverflowError`。

所以必须单独配置 `<logger name="org.apache.kafka" level="WARN" additivity="false">`，只输出到 CONSOLE。

### 5.4 不要在 KafkaAppender 外面套 `AsyncAppender`

套了之后编码会在异步线程里做，`TraceContext.traceId()` 取到的是 `N/A`。

如果以后需要彻底异步，需要在调用线程里先把 traceId 存下来再入队。这一块没有做。

### 5.5 消息末尾带换行符

每条 Kafka 消息的末尾有一个换行符。我试过 `<lineSeparator>NONE</lineSeparator>`，结果字面写进了 JSON 后面；试过空值，换行符还在。所以没有改动。下游按 JSON 解析不受影响。

### 5.6 `logback-kafka-appender` 已经归档

仓库在 2022 年被归档，不再维护，Maven 上最新版本是 2018 年的 0.2.0-RC2，它自带依赖的 `kafka-clients` 是 1.0.0。

目前显式声明 `kafka-clients` 后，由 Boot 管理成 4.1.2，和这个 appender 配合正常。以后升级 Kafka 或 Logback 出了问题，没人修，可能需要换成自己写的 appender。

### 5.7 Boot 内置的 `StructuredLogEncoder` 配到 KafkaAppender 上：没有结论

我试过把 Kafka appender 的 encoder 换成 Boot 的 `StructuredLogEncoder`（`logstash` 格式），那次运行出现了 `StackOverflowError`：Kafka 客户端创建 producer 时打的日志又回到了 `KafkaAppender`，形成递归。

我没有查清为什么当时 `org.apache.kafka` 的 WARN 限制没有生效，所以这个组合目前**没有结论**。本项目 Kafka 方案用的是第三方的 `LogstashEncoder`，已验证可用。

## 6. 验证方法

```bash
# 1. 启动应用
java -jar target/xixi-observability-demo-0.0.1-SNAPSHOT.jar --spring.profiles.active=kafka

# 2. 打一些请求
curl "http://localhost:8080/test/async-trace?s=kafka"

# 3. 在 Kafka 里查看
docker exec kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server localhost:9092 --topic <topic> --from-beginning --timeout-ms 10000
```

确认点：
- 消息是一行一个 JSON，带 `traceId`、`service`、`host`。
- 停掉 Kafka 后，接口耗时没有明显变化，stdout 里仍然有日志。

## 7. 和其他方案的对比

| | 应用直发 Kafka（本方案） | stdout + Fluent Bit 发 Kafka |
|---|---|---|
| 应用是否依赖 Kafka | 是（依赖、连接配置都在应用里） | 否 |
| Kafka 不可用时 | 这期间的日志只在 stdout，不会补发 | 采集器有磁盘缓冲，恢复后补发 |
| 启动早期和进程崩溃时的日志 | 可能丢 | 有文件兜底，不丢 |
| K8s 元数据（Pod 名、namespace 等） | 要自己通过环境变量注入 | 采集器自动补充 |
| 额外组件 | 少一个 | 多一个采集器 |

K8s 里我仍然建议 stdout 加采集器；直发方案适合需要自己控制 key 和分区、或不想引入采集器的场景。

## 8. 没有验证的部分

- Kafka 里的消息 key 具体取值：用的是主机名的哈希，我只看到了二进制 key，没有解码。
- `compression.type=lz4`：我最初配置过，之后被你注释掉了，当前方案没有压缩，压缩后的效果我没单独测试。
- 跟 SASL、SSL 的 Kafka 集群配合：没有测试。
- 高吞吐下 producer 缓冲区满时的行为：没有压测。
- 异步 appender 加 traceId 的方案：没有实现。
- Boot 内置 `StructuredLogEncoder` 与 `KafkaAppender` 的组合：见 5.7，没有结论。
