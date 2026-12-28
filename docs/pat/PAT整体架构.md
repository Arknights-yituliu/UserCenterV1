# PAT 整体架构

> 生成日期：2026-11-18
> 本文记录 PAT 的数据模型、鉴权链路、旧令牌迁移及未完成工作。接口调用文档见 §11。
> 支持用户原子重置本人有效 PAT。一次性 PAT 迁移端点已下线。

## 1. PAT 是什么，不是什么

**PAT（Personal Access Token）是「用户自签的长期凭证」，与用户会话、OAuth access_token 并列的第三类凭证。**

| 维度 | 结论 |
| --- | --- |
| 谁签发 | 用户自助（`/user/pat`），或应用后台凭 refresh_token 代签（`POST /oauth2/pat`）；两种签发都落在同一张 `tlc_pat` |
| 谁使用 | 调用方把它当请求凭证打 `/pat/**`；服务端按明文单次查库校验 |
| 有效期 | 签发时指定，上限 10 年零 1 个月；`scope` 是签发时快照，不随授权变化回溯 |
| 不是 access_token | `/oauth2/**` 链路**完全不认 PAT**；PAT 也不能拿去向 OAuth 资源端点取数 |
| 不是会话 | 它不携带登录态，不能调 `/user/**`；撤销 PAT 不影响登录 |
| 不是「只能看一次」的密钥 | 明文入库、列表回传明文，可随时回看（明确的业务取舍，见 §9） |

关键边界只有一条：**PAT 只在 `/pat/**` 被当作凭证，在其他任何地方都只是「被管理的对象」**。

## 2. 全景

```
管理面（PAT 是「被管理的对象」）
  浏览器     --会话---------->  /user/pat/**                 UserPatController   ─┐
  直连应用   --access_token-->  /oauth2/pat/{list,revoke,revoke-all} OAuthPatController ─┤
  第三方后端 --refresh_token->  POST /oauth2/pat              OAuthPatController  ─┘─> PatService ─> tlc_pat (MySQL)

消费面（PAT 是「请求的凭证」）
  调用方     --PAT----------->  /pat/**  PatAuthInterceptor ─> PatService#resolve ─> 游戏数据控制器
                                                                                        └─> AkAccountService ─> ak_* 表
```

三条链路互不纠缠：

- **会话链路**（`UserAuthInterceptor` → `/user/**`、`/auth/logout`）
- **OAuth 链路**（`OAuthAuthInterceptor` → `/oauth2/**` 资源端点）
- **PAT 链路**（`PatAuthInterceptor` → `/pat/**`）

`WebConfig` 用「URL 一级前缀 = 认证域」把三者切开，任何一个前缀都不落在两个拦截器的交集里（例外只有 `POST /oauth2/pat`，见 §5.1）。

## 3. 数据模型

### 3.1 表 `tlc_pat`

| 列 | 类型 | 说明 |
| --- | --- | --- |
| `id` | BIGINT | 主键，用户侧撤销按它定位 |
| `uid` | BIGINT | 所属用户 |
| `client_id` | VARCHAR(128) | 签发归属：用户自助固定 `this_land_cloud`；应用侧签发写 refresh_token 所属应用 ID |
| `name` | VARCHAR(50) | 用户命名的用途 |
| `token` | VARCHAR(128) **COLLATE utf8mb4_bin** | **令牌明文**，不做摘要 |
| `token_prefix` | VARCHAR(16) | 前 12 位，仅用于列表展示 |
| `scope` | VARCHAR(256) | 签发时权限快照。至少包含一个权限标识，多个用英文逗号分隔 |
| `expires_in` | BIGINT | 签发时指定的秒数（回显用） |
| `expire_time` | DATETIME | 到期时间 |
| `payload` | TEXT NULL | `PatPayload` 序列化后的 JSON 文本，不参与鉴权 |
| `last_used_at` | DATETIME NULL | 预留列，**当前没有写入点** |
| `create_time` | DATETIME | 创建（签发）时间；本表无 UPDATE 路径，故不设 `update_time` |

索引与约束：

- `uk_tlc_pat_token (token)`：明文唯一，用于「按明文精确定位」。**唯一键是 `resolve` 能安全用 `selectOne` 的前提。**
- `idx_tlc_pat_uid (uid, create_time)`：用户侧列表（按签发时间倒序）。
- `idx_tlc_pat_client (client_id)`：应用视角列表与按应用统计。
- `token` 列用 `utf8mb4_bin` 不是为了比摘要，而是**不让 `general_ci` 折叠 hex 大小写**。
- 表本身是 `utf8mb4_general_ci`，符合项目「普通业务表用 general_ci、精确比较列列级用 bin」的约定。

### 3.2 两代令牌形态

| 代际 | 形态 | 来源 | payload | 消费端取数口径 |
| --- | --- | --- | --- | --- |
| 新令牌 | `tlc_pat_` + 64 位小写 hex，共 72 字符 | `/user/pat`、`POST /oauth2/pat` | 可选 | 明日方舟按第 5.2 节选择来源，终末地按参数、payload、最近保存数据的顺序选择目标 |
| 旧令牌 | 纯 64 位小写 hex，无前缀 | 由 `oauth_custom_token` 迁移而来 | 迁移时写入 `NULL` | 明日方舟按第 5.2 节选择来源，终末地支持显式选择已绑定角色，默认读取本人最近保存的数据 |

判据是**明文形态**（`PatUtil.isPat` / `isLegacyToken`），不是任何数据库列——当初的 `tlc_pat.source` 已删除，来源可由前缀、`client_id`、`payload` 反推。

### 3.3 `payload` 结构

`payload` 是固定实体 `PatPayload`，不是任意 KV：

| JSON 键 | 类型 | 作用 |
| --- | --- | --- |
| `game_code` | String（别名 `gameCode`） | 默认档案所属游戏，精确取值 `Arknights` 或 `Arknights:Endfield`。游戏不符时忽略该默认档案，未标注时沿用原有取数规则 |
| `game_uid` | String（别名 `gameUid`） | 决定读哪个明日方舟账号 / 终末地角色 |
| `game_name` | String（别名 `gameName`） | 纯展示，不参与鉴权与取数 |
| `server_id` | String（别名 `serverId`） | 终末地服务器 ID，与 game_uid 共同定位角色；缺省或空白按空串，明日方舟忽略 |
| `source` | String | 读取明日方舟干员时，精确等于 `skland` 走森空岛路径。其他值或省略时走个人存档路径 |

规则：

- 所有字段可空：不传、传 `{}`、只填其中任意几个都合法；全空等价于 `NULL`。
- 未知键静默忽略（`ignoreUnknown=true`），旧单游戏 PAT 合并权限前需按原 scope 补充档案标识；代价是列表不再回显任意 KV。
- 序列化后 ≤ 4KB。
- 取 `game_uid` 走 `PatPayloadUtil.requireGameUid`。空白或缺失返回 `10002`，避免选中的 payload 回退到默认账号。
- `game_uid` 声明为 `String` 后，JSON 里的整型数字、布尔、浮点会被 Jackson 强转成字符串；对象/数组在请求体绑定阶段直接 `10001`。

### 3.4 存储分布

| 存储 | PAT 相关数据 | 现状 |
| --- | --- | --- |
| MySQL `tlc_pat` | 全部令牌记录 | **唯一事实来源** |
| Redis `tlc:pat:{token}`、`tlc:uid:pat:{uid}`、`tlc:pat:miss:`、`tlc:pat:lock:` | 校验缓存、索引、负缓存、单飞锁 | **只在 `RedisKeyUtil` 里预留，没有任何写入点**；默认不加缓存 |
| Redis `uc:oauth:access:{token}` | 旧链路令牌明细 | 历史迁移已清理对应旧 key；PAT 链路的 `resolve` 不读它 |
| MySQL `oauth_custom_token` | 旧自定义令牌记录 | 应用已无实体、Mapper 或访问逻辑；本次未操作已有表 |

## 4. 代码结构

### 4.1 分层与类清单

```
controller/
  user/UserPatController            用户自助：签发 / 列表 / 重置 / 撤销 / 全撤销（会话）
  oauth/OAuthPatController          直连应用：签发（refresh_token）/ 列表 / 单条撤销 / 全部撤销（access_token）
  pat/PatAkAccountController        消费面：明日方舟账号列表与干员数据（PAT）
  pat/PatEfPlayerDataController     消费面：终末地角色列表与玩家数据（PAT）
interceptor/
  PatAuthInterceptor                解析 PAT → 写上下文（仅 /pat/**）
  WebConfig                         三条链路的路径注册
common/context/
  UserContext                       三面共有身份：uid / clientId / scope
  PatContext                        PAT 独有：整个 PatPrincipal
common/util/
  PatUtil                           生成、格式判定、展示前缀
  PatPayloadUtil                    payload 取值（requireGameUid）
service/
  PatService / PatServiceImpl       管理面 + resolve
  PatPrincipal                      令牌主体（uid/clientId/scope/payload/prefixed）
mapper/TlcPatMapper                 BaseMapper（签发、查询与删除）
entity/po/TlcPat                    表实体
entity/dto/pat/PatPayload            payload 实体（请求/响应/消费端共用）
entity/dto/pat/PatIssue*Request     签入参（会话 / refresh_token 两版）
entity/vo/pat/PatIssueVO, PatVO     签发响应 / 列表项（都含明文）
```

### 4.2 依赖与复用

`PatServiceImpl` 只依赖三样东西：`TlcPatMapper`、`OAuthTokenService`、`ObjectMapper`。OAuth 侧被复用的三个方法，都是「规则本来就只有一份」的东西，不复制实现：

| 复用点 | 作用 |
| --- | --- |
| `OAuthTokenService#resolveSelfIssuedScope` | 用户侧和直连应用签发共用，至少选择一个系统可自助签发的权限。取值不受 refresh_token 自身 scope 限制 |
| `OAuthTokenService#requireDirectAuthEnabledClient` | 应用侧四个接口的统一准入：客户端启用、已审批、`direct_auth_enabled=1` |
| `OAuthTokenService#resolveRefreshToken` | 解析请求体 refresh_token（uid / clientId / scope / familyId），不消费、不轮转 |

### 4.3 上下文为什么拆成两个

- `UserContext`：**三面共有**的 `uid` / `clientId` / `scope`，控制器因此能直接复用 `requireScope`，不必为 PAT 写一套权限判断。
- `PatContext`：整个 `PatPrincipal`（额外含 `payload`、`prefixed`）。字段增长时只动「表 → 实体 → principal」，上下文类不用改，也不会有「新增 ThreadLocal 忘记清理」的串号风险。
- 两个上下文都由 `PatAuthInterceptor#afterCompletion` 统一清理。

## 5. 认证与鉴权链路

### 5.1 拦截器注册矩阵

| 路径 | 拦截器 | 说明 |
| --- | --- | --- |
| `/user/**`、`/auth/logout` | `UserAuthInterceptor` | 会话；`/user/pat/**` 由通配覆盖 |
| `/oauth2/pat`（根路径，POST） | **无**（`excludePathPatterns`） | 凭请求体 refresh_token 做协议级认证 |
| `/oauth2/pat/**`（`/list`、`/revoke`、`/revoke-all`） | `OAuthAuthInterceptor` | access_token；服务层再校验直连准入 |
| `/pat/**` | `PatAuthInterceptor` | PAT；服务层按明文查库 |
| `/internal/**` | 无 | 一次性运维端点，只能靠部署侧内网限制 |

`excludePathPatterns` 优先于 `addPathPatterns`，所以「排掉根路径、保留子路径」是可行的；写反或漏配的表现都是**「接口能访问但没校验过」**，验证时必须特意测「不带凭证」这一场景。

### 5.2 消费面时序（以明日方舟为例）

```
调用方 ── Authorization: Bearer tlc_pat_xxx ──> GET /pat/ak-accounts/operators
   │
   ├─ PatAuthInterceptor：RequestUtil 取明文（trim）
   ├─ PatUtil.isPat / isLegacyToken        格式不符 → 80001（不产生 SQL）
   ├─ PatService#resolve                   单次查库：WHERE token = ? AND expire_time > now
   │     未命中 / 已过期 → null            → 80001（不区分原因、不暴露令牌状态）
   ├─ 写 UserContext(uid/clientId/scope) + PatContext(principal)
   ├─ 控制器内 UserContext.requireScope(GAMA_DATA_READ)        不足 → 80008
   ├─ 分流：
   │     两个查询参数均非空 → listOperators(uid, akUid, source)
   │     两个参数都省略、payload 适用于当前游戏 → 按 game_uid 和 payload.source 选择森空岛或个人存档
   │     两个参数都省略、payload 为 SQL NULL → listOperators(uid, null, null) → 默认来源 → 最近变更
   └─ AkAccountService：绑定关系不通过 → 80008；通过 → 200 + Cache-Control: private, no-cache
```

要点：

- **不写缓存**：每次消费一次库查询。PAT 调用量远低于普通接口，缓存、负缓存、单飞都是「出现性能压力再加」的预案。
- **不写 `last_used_at`**：当前没有回写点，列表里这一列恒为 `null`。
- 个人存档逐次核对 `ak_account_binding_custom`，森空岛账号逐次核对 `ak_account_binding`。

终末地共用同一认证链路，控制器检查 `GAMA_DATA_READ`。新旧令牌均优先采用显式 `roleId + serverId`，其次采用 payload，均未提供时才读取本人最近保存的数据。指定目标时按角色、服务器和 PAT 所属用户校验绑定。

### 5.3 scope 判定

- 控制器调用 `UserContext.requireScope(OAuthScope)`；判定逻辑是 `OAuthScope.covers(granted, required)`，按标识精确匹配，`all` 可通配。
- 元范围 `all` **不允许自助签发**，只能由管理员写库授予机密客户端。
- PAT 的 scope 是**签发时快照**：用户之后调整应用授权，已签发的 PAT 权限不变；要变更权限就撤销重签。

### 5.4 越权防线（四层）

| 层 | 挡什么 | 失败表现 |
| --- | --- | --- |
| 拦截器 | 没有/格式不对/已过期/已撤销的 PAT | `80001` |
| scope | 令牌没有对应数据权限 | `80008` |
| 目标校验 | 只传一个查询参数、参数为空白，或选用的 payload 缺少有效的 `game_uid` | `10002` |
| 业务归属 | 目标账号或个人存档不属于该 uid | `80008` |

查询参数和 payload 用于选择读取目标。身份取自 PAT，服务按该身份校验绑定。参数或 payload 已指定目标时，查询失败会直接返回业务错误。

## 6. 接口清单

### 6.1 用户自助（会话认证）

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/user/pat` | 签发。`name`、`expires_in`、`scope` 必填，`scope` 至少包含一个权限。`client_id` 和 `payload` 可选。`client_id` 只接受 `this_land_cloud` |
| GET | `/user/pat/list` | 我的全部令牌（含明文、含已过期，`expiresInSeconds` 体现剩余时间） |
| POST | `/user/pat/reset` | 按本人有效 PAT 的 ID 原子替换，沿用原签发时长和配置 |
| POST | `/user/pat/revoke` | 按 `id` 删行，幂等 |
| POST | `/user/pat/revoke-all` | 按 uid 删全部 |

游戏预设按用户、应用、`game_code`、档案和单项游戏读写权限判重。未标注游戏的通用 PAT 和多权限 PAT 不占用档案名额。两种签发入口都先锁定所属用户，再以 READ_COMMITTED 隔离级别查询有效令牌并比较目标，重复返回 `90018`。重置依次锁定用户和原令牌，事务内删除旧记录并插入新记录。失败回滚，重置成功后再次使用旧 ID 返回 `90019`。

### 6.2 应用视角（access_token）

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/oauth2/pat` | 凭请求体 refresh_token 签发，`client_id` 取凭证所属应用，至少选择一个权限，取值与用户侧一致 |
| GET | `/oauth2/pat/list` | 当前用户的全部令牌（仅按 uid 过滤，跨应用，含用户自助签发与已过期记录） |
| POST | `/oauth2/pat/revoke` | 按 id 或 token 二选一撤销当前用户的 PAT（跨应用），按 uid + id/token 精确匹配 |
| POST | `/oauth2/pat/revoke-all` | 与 user 侧一致，仅按 uid 撤销当前用户全部 PAT（跨应用） |

四个接口都要求 `direct_auth_enabled=1`（未开通返回 `90014`）。直连应用是旧系统的用户侧管理入口，可选签发权限、列表、单条撤销与全部撤销功能与 user 侧一致。列表与撤销中的 client_id 仅用于准入校验；签发归属仍取 refresh_token 所属应用，所有操作保留 uid 归属校验。

### 6.3 消费面（PAT）

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/pat/ak-accounts/operators` | 全量读取干员，目标按显式 `akUid` 和 `source`、payload、默认来源的顺序选择 |
| POST | `/pat/ak-accounts/operators/save` | 按请求体 `source` 上传干员。`skland` 使用 `playerInfo.akUid`，其他值使用 PAT 用户本人的 `subaccountInfo.subaccountUid`。用户身份取自 PAT，复用 OAuth 保存服务及写权限校验 |
| GET | `/pat/ef-accounts/player-data` | 成对传入 `roleId` 和 `serverId`，可选择本人其他已绑定角色。省略时先取 payload，无 payload 时取最新玩家数据 |
| POST | `/pat/ef-accounts/player-data/save` | 上传终末地玩家数据。请求体顶层必填 `roleId` 和 `serverId`，不受 payload 限制。新旧 PAT 均可用，用户身份取自 PAT，首次上传自动建立绑定 |

明日方舟账号列表和终末地角色列表也提供 `/pat` 路径。详见 [PAT 接口文档第 7.7 节](PAT接口文档.md#77-账号和角色列表)。

终末地玩家数据读取需要 `gama-data.read`（或 `all`），共用 `EfPlayerDataService#getPlayerData`，响应与 OAuth 版相同，缓存头为 `private, no-cache`。选用 payload 时 game_uid 缺失不回退默认角色，server_id 缺省按空串精确定位；未绑定返回 `80008`。新增 payload 字段存入现有 JSON 文本，无需调整表结构。

终末地上传需要 `gama-data.write`（或 `all`），共用 `EfPlayerDataService#savePlayerData` 的请求、响应、事务与角色限流；目标由请求体决定，无需预先绑定，也无需 payload，不使用读取接口的选角色规则。

## 7. 生命周期语义

| 动作 | 实现 | 语义要点 |
| --- | --- | --- |
| 签发 | `INSERT tlc_pat` | 明文原样入库，`name` ≤ 50，`expires_in` ∈ (0, 10年1个月]，`scope` 至少包含一个可自助签发的权限，payload 序列化 ≤ 4KB |
| 使用 | `SELECT ... WHERE token=? AND expire_time>now` | 每次查库；过期与不存在返回同一结果 |
| 列表 | 按 uid（或 uid+client_id）查，不筛过期 | 过期记录仍在列表里，靠 `expiresInSeconds` 表达 |
| 撤销 | `DELETE` | **物理删行**，没有软删、墓碑或禁用态；生效即时 |
| 过期 | 不清理 | 行保留在表里，只被查询条件过滤；需要清理时另做归档 |
| 安全事件 | 不联动 | 改密、删应用、撤销应用授权都不碰 `tlc_pat`（见下表） |

安全事件矩阵：

| 事件 | 会话 | OAuth 令牌 | PAT |
| --- | --- | --- | --- |
| `resetPassword`（邮箱验证码） | 全踢 | 全吊销 | **不动** |
| `updatePassword`（旧密码） | 全踢 | 不动 | 不动 |
| `deleteClient` | — | 按 clientId 清理 | **不动** |
| 用户撤销某应用授权 | — | 按 uid + clientId 清理 | **不动**（已知缺口，见 §12.2） |

这是产品口径，不是遗漏：PAT 只由用户自助入口处置，避免「改个密码把用户所有自动化脚本打断」。

## 8. 已迁移旧令牌

一次性运维接口 `GET /internal/pat-migration/run` 已于 2026-11-19 下线。对应 Controller、服务接口及实现、结果对象、旧表实体/Mapper、迁移专用 `insertIgnoreBatch` 与测试均已删除，应用不再提供搬迁或清理旧 Redis 凭证的入口。

已经存入 `tlc_pat` 的旧令牌仍按原有规则校验和消费：明文不变、`payload = NULL`，继续使用 `/pat/**`。无前缀旧令牌的格式识别、默认账号/角色取数与用户管理能力均保留。

本次未操作已有数据库或 Redis 数据。

## 9. 安全模型

### 9.1 全链路明文（明确取舍）

`tlc_pat.token`、Redis 预留键、迁移写入、列表响应全部使用令牌明文，不计算 SHA-256。换来的是：令牌可回看、旧令牌无感迁移、消费端一次精确匹配、校验与吊销口径统一。

代价是四个新的敏感数据面，**必须配套**：

| 面 | 要求 |
| --- | --- |
| 数据库 | 账号最小权限；备份加密；`token` 列 bin 排序防大小写折叠 |
| Redis（启用缓存后） | 按敏感数据源管理，实例不与非敏感业务共用 |
| 接口响应 | 全程 TLS；列表响应不写访问日志、不进前端埋点 |
| 日志/监控 | 日志、异常、APM **不得出现令牌明文**；SQL 绑定参数是否被采集需单独确认（见 §12.1） |

### 9.2 错误语义

不做「令牌不存在 / 已过期 / 已撤销」的区分：`resolve` 统一返回 `null`，拦截器统一抛 `80001`。好处是不给攻击者做令牌状态探测，代价是排障只能靠服务端日志里的元数据（uid、id、name，不含明文）。

### 9.3 三条「绝不」

1. **绝不**让 PAT 进入 `/oauth2/**` 的 access_token 解析链路（要进就必须改分派顺序，且先 OAuth 后 PAT，否则每次 OAuth 调用都白付一次查库）。
2. **绝不**允许 PAT 跨用户取数。明日方舟查询由 `ak_account_binding` 或 `ak_account_binding_custom` 校验令牌用户的绑定。
3. **绝不**把明文写进日志、异常消息、监控标签、前端埋点。

## 10. 关键设计决策

| 决策 | 选择 | 理由 | 代价 |
| --- | --- | --- | --- |
| PAT 的定位 | 独立表、独立命名空间、独立拦截器 | 不污染 OAuth 链路，存量 access_token 零影响 | 多一套代码与文档 |
| 存储形态 | 全链路明文 | 可回看、旧令牌无感迁移、吊销口径统一 | 库/备份/日志都成敏感面 |
| 原子重置 | `POST /user/pat/reset` | 一次事务替换原令牌，保留权限和原签发时长 | 使用方需更新保存的令牌和 ID |
| payload | 固定实体 `PatPayload`，DB 用 TEXT | 类型安全、加字段不迁移数据、旧行容错 | 不再回显任意 KV |
| payload 列类型 | `TEXT` 而非 MySQL `JSON` | MyBatis 按 String 映射，`JSON` 列取值存在格式差异 | 无法用 DB 侧 JSON 函数查询 |
| 消费端形态 | 独立 `/pat/**`，按明文查库 | `OAuthTokenResolver` 一行不改；PAT 调用量低，无需缓存 | 每次消费一次库查询 |
| 撤销语义 | 物理删行 | 没有缓存回写，不需要墓碑 | 无法追溯「曾签发过什么」 |
| 安全事件联动 | 不联动 | 避免改密打断自动化脚本 | 改密后旧 PAT 仍可用（已知缺口） |
| 迁移端点 | 无开关、随启动注册、用完删类 | 一次性运维，不需要长期开关 | 暴露面完全依赖内网限制 |

## 11. 文档关系

| 文档 | 回答什么问题 | 读者 |
| --- | --- | --- |
| 本文 `PAT整体架构.md` | 全局长什么样、各部分怎么咬合、还差什么 | 所有人，先读这篇 |
| `docs/pat/PAT接口文档.md` | 每个接口怎么调、字段与错误码 | 调用方 |
| `docs/API.md` | 全站接口登记与认证域约定 | 所有人 |

## 12. 未完成工作

> 口径：截至 2026-11-19。分四类——**上线阻塞**、**阶段二功能**、**测试缺口**、**明确不做**。
> 已完成的文档/注释欠账（原核对报告第 6 节）不再列入。

### 12.1 上线阻塞（不闭合不应上线）

| # | 事项 | 现状 | 为什么阻塞 | 建议动作 |
| --- | --- | --- | --- | --- |
| 2 | 明文可能落日志/APM | 明文直接作为 SQL 绑定参数；MyBatis SQL 日志、慢查询日志、APM 是否采集参数尚未确认 | 一旦采集，等于把全部令牌写进日志系统，与全链路明文的补偿要求直接冲突 | 上线前确认并关闭参数采集/慢查询明细；必要时对 `tlc_pat` 相关语句单独脱敏 |
| 3 | 已有库增量 DDL 未落 | `db/schema-user.sql` 是含 `DROP TABLE` 的全量初始化脚本；`token` 列、`uk_tlc_pat_token`、删除 `source` 列都只体现在脚本里 | 直接重跑脚本会清空 `tlc_pat` | 对已有库单独执行增量变更（按项目约定，SQL 不进文档） |

### 12.2 阶段二功能未实现

| # | 事项 | 现状 | 影响 | 建议 |
| --- | --- | --- | --- | --- |
| ~~1~~ | ~~旧 6 端点未 `410 Gone`~~ | **已下线（2026-11-19）**：`UserController` 3 个 + `OAuthController` 3 个端点连同专用服务方法、DTO/VO、拦截器路径一并删除，请求直接 404（不做 410 过渡） | — | 前端若仍调用会 404，须先切到 `/user/pat/**`、`/oauth2/pat/**` |
| 2 | 前端未切换 | 用户侧/应用侧的「自定义令牌」页面仍调旧端点，而旧端点已删除 | 页面直接报错，新签发的 PAT 与旧令牌分散在两套界面 | 切到 `/user/pat/**`、`/oauth2/pat/**`；列表可直接复制明文，交互不用大改 |
| 3 | 旧表未导出删除 | `oauth_custom_token` 明文常驻；写入方端点已于 2026-11-19 下线，一次性迁移端点与旧表访问代码也已下线，本次未操作已有表 | 库里长期保留一份可用的明文副本，且与 `tlc_pat` 双份共存 | 全量导出归档（加密）后再删表/清列 |
| 4 | `last_used_at` 未回写 | 列存在，无写入点；列表恒为 `null` | 用户看不到「这把令牌最近用过吗」，异常令牌难发现 | 在 `resolve` 命中后按「距上次更新 > 5 分钟」节流更新，另起一批 |
| 5 | 撤销应用授权不清 `tlc_pat` | `revokeClientAuthorization` 只清 OAuth 令牌，未接线 | 用户撤销某应用授权后，该应用名下旧长期令牌仍可用 | 加一句按 `uid + client_id` 删行；注意别误删个人自助 PAT（其 `client_id` 固定 `this_land_cloud`） |
| 6 | 家族索引未处理 | 历史迁移只 `SREM uc:uid:oauth:{uid}`，未改写 PAT 侧或 `uc:oauth:family:*`；迁移逻辑现已下线 | 迁移来的旧令牌在刷新重放时不参与整族吊销 | 记录已有令牌的行为；如需家族吊销联动，单独设计 PAT 生命周期规则 |
| 7 | 过期判定用应用本机时间 | `resolve` 用 `LocalDateTime.now()`，方案写的是 DB `NOW()` | 多实例时钟漂移时，同一令牌可能一个节点放行、一个拒绝 | 评估改用 DB 时间，或强制 NTP + 可接受漂移 |
| ~~8~~ | ~~归一化时机不一致~~ | **已闭合（2026-11-19）**：`OAuthPatController#revoke` 在入口 trim 请求体 token，`revokeByClient` 与 `resolve` 只做精确匹配，两个方法的 javadoc 均声明「入参已归一化」 | — | — |

### 12.3 测试缺口（当前实际状态）

| 缺口 | 现状 | 建议 |
| --- | --- | --- |
| ~~`revokeByClient` 无直接单测~~ | **已闭合（2026-11-19）**：覆盖按 uid + token 跨应用删除、非直连应用返回 `90014` 且不删除、缺失身份或明文不删除、明文不存在幂等；MVC 覆盖 access_token 身份与明文 trim | — |
| ~~`listByClient` 未测准入~~ | **已闭合（2026-11-19）**：覆盖非直连应用返回 `90014` 且不查库、缺失用户或应用身份不查库、跨应用列表仅按当前 uid 查询（含明文与已过期记录） | — |
| `UserPatController` 无端到端测试 | 4 个端点只有服务层单测 | 补 MVC 测试（尤其 `revoke-all` 的越权边界） |
| ~~消费端响应与 OAuth 版一致性~~ | **已失效（2026-11-19）**：OAuth 侧 `custom-tokens` 响应（`OAuthCustomTokenVO`）随端点下线一并删除，已无比对对象；`/oauth2/pat/**` 与 `/user/pat/**` 共用 `PatVO`，本身同源 | — |
| 过期行返回 `null` 无断言 | `.gt(expireTime, now)` 加在 wrapper 上，单测 mock 掉 `selectOne` 后验证不到 | 用集成测试或捕获 wrapper 条件断言 |
| ~~OAuth2 PAT 管理入口鉴权边界~~ | **已闭合（2026-11-19）**：`OAuthPatMvcTest` 复用生产 `WebConfig`，覆盖列表、单条撤销和全部撤销缺少 access_token；`OAuthPatDirectAuthMvcTest` 使用真实 PAT 服务覆盖四个接口拒绝未开通直连、停用、未审批的应用且不访问 PAT 数据 | — |

### 12.4 已知缺口（接受或待定）

| 缺口 | 后果 | 当前处置 |
| --- | --- | --- |
| 孤儿令牌（Redis 有、旧表无） | 迁不了 | 留在旧桶自然过期，接受 |
| 明文列表的展示风险 | 列表页可直接复制令牌，成为分发渠道 | 已要求 TLS + 不落日志/埋点；前端侧需自查 |
| `payload` 标量强转 | `true` / `1.5` 会被强转成字符串，不在取值层拒绝 | 由绑定校验兜底（`80008`），行为已用测试固化 |
| 无「最近使用」审计 | 见 12.2 第 4 项 | 延后 |

### 12.5 明确不做（避免后来人重复提）

| 项 | 为什么不做 |
| --- | --- |
| PAT 联动改密 / 删应用 | 产品口径：PAT 只由用户自助撤销；改密打断用户全部自动化脚本不可接受 |
| Redis 校验缓存 | PAT 调用量低，一次库查询足够；缓存会新增一处明文副本与失效一致性问题 |
| PAT 调用 `/oauth2/**` | 需要改认证分派顺序，且会给每次 OAuth 调用增加一次 miss 成本；当前无需求 |
| 软删 / 墓碑 | 没有缓存回写，删行即生效，不需要墓碑 |
| 摘要存储 | 与「列表可回看、旧令牌无感迁移」的诉求直接冲突，是全链路明文的取舍本身 |

## 13. 变更记录

### 2026-11-19 一次性 PAT 迁移接口下线

删除 `GET /internal/pat-migration/run` 及其 Controller、迁移服务、结果对象、旧表实体/Mapper、`TlcPatMapper.insertIgnoreBatch` 和专用测试。已迁入 `tlc_pat` 的旧令牌继续通过 `/pat/**` 使用；未操作已有数据库或 Redis 数据。下方收尾记录为同日较早阶段的历史状态。

### 2026-11-19 旧直签链路收尾

| 变更 | 内容 | 影响面 |
| --- | --- | --- |
| 旧 6 端点下线 | 删除 `GET/POST /user/oauth/custom-tokens`、`POST /user/oauth/custom-tokens/revoke`、`POST /oauth2/token/from-refresh`、`GET /oauth2/custom-tokens`、`POST /oauth2/custom-tokens/revoke`；连带删除 6 个服务方法、5 个专用私有方法、2 个常量（`USER_SELF_CLIENT_ID`、`MAX_DIRECT_ISSUE_TTL_SECONDS`）、`OAuthCustomTokenVO` 与两个 revoke 请求 DTO、`WebConfig` 中 `/oauth2/custom-tokens/**` 拦截路径、`OAuthTokenServiceImpl` 对 `OAuthCustomTokenMapper` 的依赖 | 请求直接 404，非 410 过渡；长期凭证统一走 `/user/pat`、`/oauth2/pat` |
| 旧表降级为只读 | `oauth_custom_token`、`OAuthCustomToken`、`OAuthCustomTokenMapper.countAlive/selectAliveAfterId` 保留，仅供 `PatMigrationServiceImpl` 只读遍历；不再有写入方 | 表冻结，导出归档后可随迁移端点一并删除 |
| token 归一化收口 | `OAuthPatController#revoke` 在入口 trim 请求体 token；`revokeByClient`、`resolve` 只做精确匹配并在 javadoc 声明入参已归一化 | 修掉「三层各管一段」的一致性债，`"   "` 不再出现「请求成功但删 0 行」 |
| 迁移端点改 GET | `PatMigrationController#run` 由 `POST` 改为 `GET /internal/pat-migration/run`，便于运维直接在浏览器触发 | 暴露面更依赖内网限定，需防止 GET 探测误触发；仍属一次性端点，跑完即删 |

> 本文只记录接口与契约层变更；建表脚本形态调整不在本记录范围。
