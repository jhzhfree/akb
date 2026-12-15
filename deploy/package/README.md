# AI Knowledge OS 离线安装包

## 一、安装

```bash
tar -xzf ai-knowledge-<VERSION>.tar.gz
cd ai-knowledge-<VERSION>
sha256sum --check SHA256SUMS
./install.sh
```

安装脚本会在当前目录生成 `.env`（源自 `.env.example`）。**上线前必须修改**其中所有
`CHANGE_ME` 占位值，并确认模型服务地址：

```ini
LLM_BASE_URL=http://<模型服务地址>:11434
LLM_MODEL=qwen2.5:7b
EMBEDDING_MODEL=nomic-embed-text
EMBEDDING_DIM=768
```

## 二、启停

```bash
./start.sh            # 启动全部服务
./status.sh           # 查看容器状态与健康端点
./logs.sh backend     # 跟随单个服务日志；不带参数则跟随全部
./stop.sh             # 停止服务（保留数据卷）
./uninstall.sh        # 停止并删除数据卷（不可恢复）
```

### 接入 Octop 员工知识库

在 `.env` 配置 `AKB_OCTOP_EMPLOYEE_ISSUER`、`AKB_OCTOP_EMPLOYEE_AUDIENCE`、`AKB_OCTOP_EMPLOYEE_INSTANCE`、`AKB_OCTOP_EMPLOYEE_KEY_CODE`，并填写 `AKB_OCTOP_EMPLOYEE_PUBLIC_KEY_SOURCE` 与 `AKB_OCTOP_EMPLOYEE_LINKS_SOURCE` 为宿主机的绝对文件路径。公钥使用 RSA PEM，映射文件为 Octop 用户 ID 到 AKB 账号 ID 的一对一 JSON 对象。维护期间使用同一 Compose 文件组合。

```bash
export COMPOSE_FILE=docker-compose.yml:docker-compose.octop-employee.yml
docker compose config --quiet
./start.sh
```

## 三、默认访问地址

| 服务 | 地址 | 说明 |
| --- | --- | --- |
| 前端 | `http://<HOST>:8088` | 可在 `.env` 用 `PUBLIC_HTTP_PORT` 调整 |
| 后端 API | `http://<HOST>:8080/swagger-ui.html` | `BACKEND_HTTP_PORT` |
| Prometheus | `http://<HOST>:9090` | `PROMETHEUS_HTTP_PORT` |
| Grafana | `http://<HOST>:3000` | `GRAFANA_HTTP_PORT`，默认 `admin/admin123` |

## 四、目录说明

```
.
├── docker-compose.yml   # 发布编排（固定项目名 knowledge-os）
├── release.env          # 版本号与镜像前缀，由打包脚本写入
├── .env / .env.example  # 运行配置
├── images/              # 离线镜像包，install.sh 自动 docker load
├── monitoring/          # Prometheus 抓取规则、告警、Grafana 面板
├── install.sh start.sh stop.sh status.sh logs.sh uninstall.sh
└── README.md
```

## 五、数据与升级

- 数据全部存放在命名卷（`mysql_data`、`neo4j_data`、`milvus_data`、`elasticsearch_data` 等），
  项目名固定为 `knowledge-os`，`./stop.sh` 不会丢数据。
- 升级前备份数据卷及当前 `.env`。在新目录校验并执行 `./install.sh`，迁移配置后通过 `./start.sh --wait` 启动。原有 Compose 项目名和数据卷名保持一致。
- 内置 Elasticsearch 以 `elastic` 用户在 Compose 私有网络提供服务。复用数据卷时填写该卷已有凭据，默认地址为 `http://elasticsearch:9200`。接入外部 Elasticsearch 时配置其 HTTPS 地址、账号及信任链。
- MinIO 继续使用 `milvus_minio` 卷和同一版本。企业已有镜像仓库时，可以通过 `AKB_MINIO_IMAGE`、`AKB_ELASTICSEARCH_IMAGE` 指定兼容镜像，并在制包前验证拉取和启动。
- 端口冲突：修改 `.env` 中的 `*_HTTP_PORT` 后重新 `./start.sh`。

## 六、常见问题

**ai-service 启动后调用模型失败**：检查 `.env` 中是否为 `LLM_BASE_URL` 与 `LLM_MODEL`
（不是 `OLLAMA_BASE_URL`）。若模型服务跑在容器宿主本机，填 `http://host.docker.internal:11434`。

**检索无结果**：`EMBEDDING_DIM` 必须与模型输出维度一致，`nomic-embed-text` 为 `768`。
切换 embedding provider 后需重建索引。
