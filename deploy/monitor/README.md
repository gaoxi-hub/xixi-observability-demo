# Prometheus + Grafana 监控

```
Spring Boot（/actuator/prometheus）← Prometheus 每 15 秒抓取 ← Grafana 查询并画图
```

## 文件

| 文件 | 作用 |
|---|---|
| `docker-compose.yml` | Prometheus（v3.14.0）、Grafana（13.2.1），数据保存在 Docker volume 里 |
| `prometheus/prometheus.yml` | 抓取配置：Prometheus 自己，加上所有 Spring Boot 应用 |
| `prometheus/targets/apps.yml` | **要监控的应用地址**，改了会在 30 秒内自动生效，不用重启 |
| `grafana/provisioning/datasources/prometheus.yml` | 自动创建 Prometheus 数据源 |
| `grafana/provisioning/dashboards/dashboards.yml` | 自动加载 `grafana/dashboards/` 下的面板 |
| `grafana/dashboards/spring-boot-overview.json` | “Spring Boot 应用概览”面板 |

## 启动

```bash
cd deploy/monitor
docker compose up -d
```

- Prometheus：http://localhost:9090（Status → Targets 查看抓取状态）
- Grafana：http://localhost:3000，账号 `admin` / `admin`，面板在 Dashboards → Spring Boot 文件夹里

## 应用侧的接入

应用的 `application.yml` 里有这一段（已经加好）：

```yaml
management:
  endpoints:
    web:
      exposure:
        include: health,info,prometheus   # 暴露 /actuator/prometheus
  metrics:
    tags:
      application: ${spring.application.name}   # 所有指标带上 application 标签
    distribution:
      percentiles-histogram:
        http.server.requests: true               # 输出直方图，才能算 P95、P99
```

依赖是 `spring-boot-starter-actuator` 加 `micrometer-registry-prometheus`，pom 里本来就有。`WebLogFilter` 不处理 `/actuator` 开头的请求，所以 Prometheus 每 15 秒抓取一次不会刷日志。

**改完配置后要重启应用**，访问 `http://localhost:<端口>/actuator/prometheus` 能看到文本格式的指标，就说明接入成功。

## 新增一个应用

1. 应用里加同样的 `management` 配置，并设置 `spring.application.name`。
2. 在 `prometheus/targets/apps.yml` 里加一组：
   ```yaml
   - targets:
       - host.docker.internal:8081
     labels:
       env: local
   ```
3. Grafana 面板顶部的“应用”下拉框会自动出现新应用，不用改面板。

地址是 Prometheus 容器能访问到的地址：应用跑在宿主机上就用 `host.docker.internal:端口`；应用也在 Docker 里的话，把它和 Prometheus 放进同一个 Docker 网络，用容器名。

## 面板内容

| 区域 | 面板 |
|---|---|
| 概览 | 运行时间、QPS、5xx 比例、P95 延迟、堆内存使用率、CPU 使用率 |
| HTTP 请求 | 请求量（按接口、状态码）、延迟 P50/P95/P99、平均耗时（按接口）、5xx 请求量 |
| JVM | 堆内存、GC 暂停、线程数、CPU |
| 线程池与日志 | 线程池活跃线程、队列里等待的任务（`asyncExecutor`、`traceExecutor`、`taskScheduler`）、日志条数（按级别） |

HTTP 面板排除了 `/actuator` 开头的接口。

## 常用命令

```bash
# 重新加载 Prometheus 配置（改了 prometheus.yml 之后）
curl -X POST localhost:9090/-/reload

# 看抓取状态
curl -s localhost:9090/api/v1/targets

# 停止（保留数据）/ 停止并删除数据
docker compose down
docker compose down -v
```

## 注意

- **抓取失败时 Targets 页面会显示 DOWN**，常见原因：应用没重启（`/actuator/prometheus` 返回 404）、端口写错、应用没启动。
- **容器名用了 `xixi-prometheus`、`xixi-grafana`**，避免和本机以前创建的 `prometheus`、`grafana` 容器重名。
- **Grafana 用的是默认账号密码 `admin` / `admin`**，只适合本机演示。
- **Prometheus 数据保留 7 天。**
