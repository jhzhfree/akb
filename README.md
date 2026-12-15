# AI 原生企业知识库平台 1.1.1

GitHub 仓库：`https://github.com/jhzhfree/llmkb`

企业知识全生命周期平台：以 MySQL 保存权威知识状态，以 Elasticsearch、Milvus、Neo4j 提供可重建检索视图，并通过 Transactional Outbox 保证索引最终一致。

## 技术栈

- Vue 3 + Vite + Element Plus
- Spring Boot 2.7.18 + Java 8 + MyBatis + Flyway + MySQL
- Python 3.10 + FastAPI
- Elasticsearch + Milvus + Neo4j
- Redis
- Prometheus + Grafana
- 可选 Ollama / BGE Reranker

## 核心能力

- 数据源/文档/ContentUnit/Evidence 管理
- Knowledge Card / Claim 知识抽取与治理
- AI + 规则 + 人工裁决
- 冲突检测与生命周期状态
- Elasticsearch BM25 + Milvus Vector + Neo4j Graph 多路检索
- Weighted RRF + Reranker + Context Assembly
- Query Trace / Citation / Provider observability
- Transactional Outbox + Index Worker + Retry/Dead Letter/Replay
- 索引蓝绿发布、MySQL 权威快照、Checksum/High-Watermark 校验
- Prometheus/Grafana SLO
- 运维 RBAC

## 快速启动

```bash
cp .env.example .env
./scripts/check-v11.sh
make up
./scripts/wait-ready.sh
```

默认入口：

- Frontend: `http://localhost:8088`
- Backend: `http://localhost:8080`
- AI Service: `http://localhost:12000`
- Grafana: `http://localhost:3000`

## 研发文档

第一次参与开发建议按以下顺序阅读：

1. [研发工程师详细开发手册](docs/DEVELOPER-GUIDE.md)
2. [代码架构导读](docs/ARCHITECTURE-CODE-WALKTHROUGH.md)
3. [代码规范](docs/CODE-STANDARDS.md)
4. [调试与测试手册](docs/DEBUGGING-TESTING-GUIDE.md)
5. [常见改动 Playbook](docs/CHANGE-PLAYBOOK.md)

发版与交付说明（版本 1.1.1）：

- [V1.1 功能发布说明](docs/V1.1-RELEASE-NOTES.md)（做什么、验收标准、约束、下个版本方向）
- [V1.1 发版清单与交付说明](docs/V1.1-RELEASE-MANIFEST.md)（功能清单与实现程度/限制、部署方式、升级包类型、交付形态）
- [V1.1 功能清单与缺口排期](docs/V1.1-FEATURE-SCOPE.md)（首发版本规划与工程缺口）

架构/历史专项说明：

- `ARCHITECTURE.md`
- `TRANSACTIONAL-OUTBOX-INDEX-WORKER.md`
- `DUAL-RETRIEVAL-ELASTICSEARCH-MILVUS.md`
- `PERFORMANCE-CAPACITY-PLAN-V1.1.md`

## 设计边界

```text
Java Backend
  = 业务状态 / 事务 / 权限 / 治理 / Outbox / 发布

Python AI Service
  = 解析 / 抽取 / Embedding / Retrieval / Rerank / LLM / Graph算法

MySQL
  = authoritative state

Elasticsearch / Milvus / Neo4j / Local JSON
  = rebuildable retrieval views
```

**Knowledge cannot exist without evidence.** 未审批 Card/Claim 不允许进入正式问答召回。

## 开发检查

```bash
./scripts/check-v11.sh
```

该 Gate 覆盖 Python smoke、检索/Outbox/蓝绿契约、Flyway/MyBatis、Java 8 兼容、代码可读性、研发文档、YAML/交付文件等。

Docker/Maven 环境还应执行：

```bash
cd backend
mvn test
mvn -Pintegration-test verify

cd ../frontend
npm ci
npm run build
```

发版验收还需运行 `make lint-python` 和 `./scripts/check-v11.sh`。冒烟脚本通过 pytest 执行知识流水线、查询改写回退和蓝绿索引用例，并分别校验 Flyway 版本及 Mapper 契约。目标环境的双引擎和权限验收见发布清单。[发布清单](docs/V1.1-RELEASE-MANIFEST.md)

也可复用验收环境中已启动的 MySQL。每次运行创建一个空测试库，为测试账号授予该库权限，然后设置以下变量。测试会检查库为空，再由 Flyway 创建表并执行员工授权、审计和检索回归。

```bash
export AKB_IT_MYSQL_URL='jdbc:mysql://127.0.0.1:3306/akb_identity_it?connectionTimeZone=UTC'
export AKB_IT_MYSQL_USER=akb_test
export AKB_IT_MYSQL_PASSWORD="$(< /run/secrets/akb-test-password)"
mvn -f backend/pom.xml -Pintegration-test verify
```

验收结束后由测试环境维护者清理测试库。省略这些变量时，集成测试沿用 Testcontainers 自动启动和关闭 MySQL。
