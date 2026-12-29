# Agent 来源目录

POST /api/knowledge/agent/sources 使用当前 AKB 会话的 Bearer 令牌。仅接受已登录、状态为 ACTIVE 且具备 search:query 的用户。请为每位使用者单独配置会话与 ACL 主体，账号编码和主体编码须完全一致。

```json
{"knowledgeBaseId": 5, "keyword": "维护"}
```

关键词去除两端空白后须为 1 到 80 个字符。先检查当前用户对知识库的读取权限，再由 MySQL 在同一条查询中检查有效 ACL 主体、知识库和来源的 ACTIVE 状态和授权标签。查询沿用用户、角色、部门的标签并集。无标签的有效主体只能查公开来源，主体缺失或停用时连公开标题也不可见。每次检索复查当前权限，不接受模型给出的用户、标签或其他请求头代替登录态。

返回标准 ApiResponse。data 只包含 code 和 title，按来源 ID 倒序最多五条，标题最多 160 字符。关键词使用字面子串匹配。内容正文、文件路径、来源 URI、ACL 标签和全库计数均不返回。读取实际文档时须按该次会话重新授权，不能凭来源编号放行。

## 验证

在 backend 目录运行 Maven test。另用空的临时 MySQL 8 数据库配置 AKB_LAB_URL 和 AKB_LAB_PASSWORD，使用专用 lab 账号执行 mvn -Dtest=AgentSourceIT test。该测试安装 V11 ACL 表并使用临时来源表，验证授权、撤权、主体停用、知识库禁用、其他库、禁用来源及未登记主体。不要在生产库运行。

## Octop 接入验收

使用同级 Octop 的 plugins/governed-operations。试点采用固定用户会话，不支持动态用户委派。先用测试账号登录获取会话，配置其专用 OPS_AKB_TOKEN 和 OPS_KB。准备两个命中相同关键词的来源，其中一个公开，一个标记 ops。登记与该用户编码一致的有效 ACL 主体。

1. 不授予标签，仅返回公开标题。
2. 授予 ops，原会话可查询两个标题。
3. 停用 ACL 主体，返回空列表。
4. 切换为无效会话，插件只返回 UNAVAILABLE。

本轮使用本地 AKB、MySQL 8、Redis 和临时 TLS 证书实际执行以上步骤。另由单元测试验证知识库读取权被撤销后不访问来源表。测试数据和密钥不纳入版本库。

## 正文片段授权

POST /api/knowledge/agent/passages 只用于内部网关调用。部署前用独立密钥管理系统配置 AKB_GATEWAY_KEY，至少 32 个随机字符。网关通过 X-AKB-Gateway 提交相同值，Authorization 仍需有效的 AKB 用户会话。未配置密钥时正文接口拒绝访问。隔离客户端网络与该入口，禁止在反向代理记录上述请求头、正文和响应。

示例请求体如下。

```json
{"knowledgeBaseId":1,"keyword":"维护","expectedSubject":"已登记用户编码"}
```

expectedSubject 只用于核对登录身份。检索要求有效主体、活动知识库、活动来源及版本、就绪文档和活动片段。来源及片段各自有标签时，两层都要命中。任一层不满足时不返回该片段。关键词按字面匹配前 800 个字符，按片段 ID 倒序返回最多 3 个片段，字段限定为 source、unit、revision、text。返回头设置 no-store。

授权撤销由下一次请求读取数据库后生效。网关在交付前复查，禁止客户端自行缓存后跳过检查。检查范围仅覆盖本接口，已有搜索、下载、问答接口的权限与配置需要分别管理。AgentSourceIT 使用隔离 MySQL 验证撤销两层标签、停用主体和禁用片段。AgentSourceTest 验证缺少网关密钥、身份不匹配与知识库失权。
