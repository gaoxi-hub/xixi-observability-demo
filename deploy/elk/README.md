# ELK：Logstash 从 Kafka 读日志写入 Elasticsearch

```
应用（--spring.profiles.active=kafka）→ Kafka topic → Logstash → Elasticsearch → Kibana
```

## 文件

| 文件 | 作用 |
|---|---|
| `docker-compose.yml` | Logstash（默认）；Elasticsearch、Kibana 在 `full` profile 里 |
| `logstash/pipeline/kafka-to-es.conf` | Kafka input → 决定索引名 → Elasticsearch output |
| `logstash/templates/app-log-template.json` | 索引模板，匹配所有 `*-log-*` 索引：`traceId`、`service`、`level` 等是 keyword，`message`、`stack_trace` 是 text，副本数 0 |

## 索引命名：每个应用一个索引，名字由应用自己决定

索引名格式：`<应用索引前缀>-log-<日期>`，例如 `xixi-obs-demo-log-2026.11.29`。Logstash 里没有写死任何应用名。

**应用侧**：在 `application-kafka.yml` 里配置自己的前缀（每个应用写自己的）：

```yaml
app:
  logging:
    index: xixi-obs-demo      # 不写时用 spring.application.name
```

应用会在发往 Kafka 的每条日志里带一个 `log_index` 字段（`logback-kafka.xml` 里的 `customFields`）。

**Logstash 侧**（`kafka-to-es.conf`）：按下面的优先级取前缀，放进 `[@metadata][index_base]`：

1. 日志里的 `log_index`
2. 没有的话用 `service`（应用名）
3. 都没有就用 `unknown`

然后转成小写、把非法字符换成 `-`（Elasticsearch 索引名必须小写），再用 `%{[@metadata][index_base]}-log-%{+YYYY.MM.dd}` 作为索引名。`log_index` 字段会从文档里去掉，`@metadata` 不会写进 Elasticsearch。

新增一个应用时，只需要让它往同一个 topic（或 Logstash 订阅的 topic）发日志并配置好自己的 `app.logging.index`，Logstash 不用改。

## 启动

```bash
cd deploy/elk

# 方式一（默认）：只起 Logstash，复用 ~/env/elk 里已经运行的 Elasticsearch 和 Kibana
docker compose up -d

# 方式二：整套都起，要先停掉已有的 Elasticsearch、Kibana（端口 9200、5601 会冲突）
ES_HOSTS=http://elasticsearch:9200 docker compose --profile full up -d
```

可以用环境变量覆盖：

| 变量 | 默认值 |
|---|---|
| `KAFKA_BOOTSTRAP_SERVERS` | `host.docker.internal:9092` |
| `ES_HOSTS` | `http://host.docker.internal:9200` |

Kafka 用的是 `~/env/kafka` 里的那个，它对外公布的地址是 `host.docker.internal:9092`，所以容器里也用这个地址。

订阅的 topic 直接写在 `kafka-to-es.conf` 的 `topics` 里（当前是 `xixi-obs-demo-logs`），要和应用 `application-kafka.yml` 里的 `app.logging.kafka.topic` 保持一致。

改了 `kafka-to-es.conf` 或模板后，需要重启 Logstash：`docker compose restart logstash`。

## 验证

```bash
# Logstash 启动完成
docker logs logstash 2>&1 | grep "Pipeline started"

# 索引和文档数
curl "localhost:9200/_cat/indices/*-log-*?v"

# 消费进度（LAG 为 0 表示已经读完）
docker exec kafka /opt/kafka/bin/kafka-consumer-groups.sh \
  --bootstrap-server localhost:9092 --describe --group logstash-app-logs

# 按 traceId 查
curl "localhost:9200/xixi-obs-demo-log-*/_search" -H 'Content-Type: application/json' \
  -d '{"query":{"term":{"traceId":"<完整 traceId>"}}}'
```

Kibana：http://localhost:5601 → Discover，需要先为这个应用创建 data view：

```bash
curl -X POST "http://localhost:5601/api/data_views/data_view" -H "kbn-xsrf: true" -H "Content-Type: application/json" \
  -d '{"data_view":{"title":"xixi-obs-demo-log-*","name":"xixi-obs-demo-log","timeFieldName":"@timestamp","id":"xixi-obs-demo-log"}}'
```

## 注意

- **索引按 UTC 日期命名。** `%{+YYYY.MM.dd}` 用的是 UTC，北京时间 8 点以前的日志会落在前一天的索引里。
- **模板的匹配规则 `*-log-*` 很宽。** 它会匹配所有名字里带 `-log-` 的索引，包括 Kibana 自己的 `.kibana-event-log-ds`。所以模板的优先级设成了 10，比 Kibana 自己的模板（50）低，不会抢走它的索引。想改成更高优先级，需要先确认不会影响别的索引，否则 Elasticsearch 会拒绝安装模板（报 `would cause data streams ... to no longer match a data stream template`）。
- **没有 `log_index` 的老日志会按 `service` 落到别的索引。** 例如加这个字段之前发到 Kafka 的日志，只有 `service`（`xixi-observability-demo`），会写到 `xixi-observability-demo-log-<日期>`，而不是 `xixi-obs-demo-log-<日期>`。
- **第一次启动会从 topic 最早的消息读起**（`auto_offset_reset => earliest`）。想重新读一遍：停掉 Logstash，用 `kafka-consumer-groups.sh --reset-offsets --to-earliest --execute` 重置消费组 `logstash-app-logs`，并先删掉已经写入的索引，否则会重复。
- **Elasticsearch 不允许用通配符删索引**（`action.destructive_requires_name`），删除时要写完整索引名。
- **没有开启 Elasticsearch 的安全认证**，和 `~/env/elk` 里保持一致，只适合本机演示。
- **json codec 要关掉 ECS 兼容**：Logstash 8 默认会把原始消息再存一份到 `event.original`，存储量翻倍，管道里在 codec 上设置了 `ecs_compatibility => "disabled"`。
