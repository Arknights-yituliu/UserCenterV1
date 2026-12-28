# PAT（个人访问令牌）接口文档

> 名称兼容：示例统一使用 `TCL-Token`、`TCL-Client-Id`、`tcl_ticket`；对应入口仍接受旧名称 `UC-Token`、`UC-Client-Id`、`uc_ticket`。同一项新旧名称同时提供且非空值不一致时返回 `10001`；令牌解析仍优先使用 `Authorization: Bearer`。此说明不新增端点的认证要求，也不改变归档接口的历史状态。

> 面向调用方：本系统自有前端、已开通直连认证的应用后端、以及需要用长期凭证读取数据的脚本/服务。
> 存储、迁移和消费端链路见 [PAT 整体架构](PAT整体架构.md)，接口总览见 [API 文档](../API.md)。
> 2026-12-16 更新了游戏预设判重、用户侧原子重置和终末地角色选择规则。

## 1. 快速上手

三步即可用 PAT 读数据：

```bash
# 1. 用登录会话签发一枚 PAT（记得在 payload 里指定要读的游戏账号）
curl -X POST https://<host>/user/pat \
  -H 'Content-Type: application/json' \
  -H 'Authorization: Bearer <会话token>' \
  -d '{"name":"我的脚本","expires_in":2592000,"scope":"gama-data.read","payload":{"game_code":"Arknights","game_uid":"12345678","game_name":"明日方舟","source":"skland"}}'
# 响应 data.token 就是明文令牌，形如 tlc_pat_<64位hex>

# 2. 随时可以回看（服务端保存明文，不怕丢）
curl https://<host>/user/pat/list -H 'Authorization: Bearer <会话token>'

# 3. 用 PAT 调消费面接口
curl https://<host>/pat/ak-accounts/operators -H 'Authorization: Bearer <PAT明文>'
```

**容易搞错的一点**：`/user/pat/**` 和 `/oauth2/pat/**` 是**管理** PAT 的接口，凭证仍是会话 / access_token；唯一例外是 `POST /oauth2/pat`（凭请求体 refresh_token 签发，见 6.1）。只有 `/pat/**` 才把 PAT 当作请求凭证。

## 2. 认证域与凭证形态

### 2.1 URL 一级前缀 = 认证域

| 前缀 | 认证域 | 凭证 | 拦截器 |
| --- | --- | --- | --- |
| `/user/**` | 用户会话 | 登录后返回的会话 token | `UserAuthInterceptor` |
| `/oauth2/**` | OAuth access_token | 授权签发的访问令牌（**例外**：`POST /oauth2/pat` 用请求体 refresh_token） | `OAuthAuthInterceptor` |
| `/pat/**` | **PAT** | 个人访问令牌明文 | `PatAuthInterceptor` |
| `/open/**` | 完全公开 | 无 | 无 |
| `/internal/**` | 不对外 | 无（须限定内网） | 无 |

三类凭证**互不识别**：PAT 不能当 access_token 用，`/oauth2/**` 链路也不认 PAT；反之亦然。

### 2.2 两代令牌

消费面同时接受两种形态，两者都是明文入库、明文比对。明日方舟读取按第 7.2 节选择目标，上传接口按请求体指定目标。

| 代际 | 形态 | 来源 | 终末地玩家数据读取 |
| --- | --- | --- | --- |
| 新令牌 | `tlc_pat_` + 64 位小写 hex，共 **72 字符** | `POST /user/pat` 或 `POST /oauth2/pat` | 先查显式目标，再查 payload，两者均无时读取本人最近保存的数据 |
| 旧令牌 | 纯 **64 位小写 hex**，无前缀 | 由存量自定义令牌迁移进 `tlc_pat` | 同上。迁移时 payload 为空 |

> 旧令牌迁移时**原样保留明文**写入新表，不换形态、不重算任何值。已经发出去多年的凭证，调用方无需更换字符串，只需把请求打到 `/pat/**`。

### 2.3 怎么携带凭证

优先 `Authorization: Bearer <PAT明文>`，也支持 `TCL-Token: <PAT明文>`；两者都取时以 `Authorization` 为准，值会自动 `trim()`。

```http
GET /pat/ak-accounts/operators HTTP/1.1
Authorization: Bearer tlc_pat_0123456789abcdef...
```

凭证**不得**放在 URL 查询串里。

### 2.4 旧 API → 新 API 对应关系

> **2026-11-19 起**，旧「自定义有效期 access_token」链路的 6 个端点已从代码中删除，请求直接返回 **404**——不是 410 过渡，也没有兜底响应。旧调用方按下表改打新地址即可。

| 旧 API（已下线） | 原用途 | 新 API | 差异要点 |
| --- | --- | --- | --- |
| `POST /user/oauth/custom-tokens` | 用登录会话换一个长有效期 access_token | `POST /user/pat` | 新端点签发的是 **PAT**（`tlc_pat_` 前缀），不是 access_token；消费面从 `/oauth2/**` 换成 `/pat/**`；`name` 仍必填、`expires_in` 上限不变，新增可选 `payload`（`game_uid` 决定读谁的干员数据） |
| `GET /user/oauth/custom-tokens` | 「我的自定义令牌」列表 | `GET /user/pat/list` | 字段基本对齐，新增 `tokenPrefix`、`payload`、`lastUsedAt`、`expiresInSeconds`；迁移来的旧令牌 `payload=null` |
| `POST /user/oauth/custom-tokens/revoke` | 按明文吊销我的一条令牌 | `POST /user/pat/revoke` | 改为按 `id` 撤销（列表项自带 `id`），不再按明文；另有 `POST /user/pat/revoke-all` 一键全撤销 |
| `POST /oauth2/token/from-refresh` | 拿 refresh_token 换长有效期 access_token | `POST /oauth2/pat` | 同样「不消费、不轮转」refresh_token，但产出 PAT；不再接受 `client_id`，归属由凭证自身决定；不再产出新的长期 access_token |
| `GET /oauth2/custom-tokens` | 应用视角的签发记录列表 | `GET /oauth2/pat/list` | 准入仍是 `direct_auth_enabled=1`；改为按当前用户 `uid` 查询全部 PAT，跨应用返回，不再按 `clientId` 过滤 |
| `POST /oauth2/custom-tokens/revoke` | 应用视角按明文吊销 | `POST /oauth2/pat/revoke` | 支持 `id` 或 `token` 二选一，精确删除当前用户的 PAT（跨应用），调用应用须开通直连认证，幂等 |

配套变化：

- **已发出去的旧令牌字符串不用换**。迁移后它们原样留在 `tlc_pat`，调用方只把请求地址从 `/oauth2/**` 改成 `/pat/**`。
- 旧链路与一次性 PAT 迁移端点均已下线，应用不再访问 `oauth_custom_token` 表（见第 8 节）。
- 旧端点配套的服务方法、DTO/VO 与拦截器路径已一并删除，代码里不再有兼容分支；遇到 404 请直接改调新地址，不要指望灰度开关。

## 3. 通用约定

### 3.1 请求与响应

- 管理面请求体为 `Content-Type: application/json`。字段名同时接受下划线与驼峰：`expires_in` / `expiresIn`、`client_id` / `clientId`。
- 统一响应体 `{ "code": 200, "msg": "操作成功", "data": ... }`；**是否成功以 `code` 判断**，不要只看 HTTP 状态码。
- 时间字段为 `LocalDateTime` 序列化后的 ISO 8601 字符串（如 `2026-12-18T15:00:00`）。
- 列表接口的 `expiresInSeconds` 为**剩余有效期（秒）**，`≤ 0` 表示已过期；已过期记录仍会出现在列表里，不会自动清除。

### 3.2 错误码

| code | 含义 | 本接口族中的典型触发点 |
| --- | --- | --- |
| `10001` | 参数错误 | `name` 空/超长、`expires_in` 非正或超上限、`payload` 字段类型不匹配（如传数组）或序列化后超 4KB、`client_id` 传了非保留值、`id`/`token` 为空 |
| `10002` | 参数校验失败 | 查询参数不成对或为空白，所选 payload 缺少可用的 `game_uid`，DTO 校验失败，或无可用的默认数据 |
| `80001` | 未登录或登录已失效 | 消费面 PAT 缺失、格式不符、查不到或已过期；管理面会话/access_token 失效 |
| `80008` | 无权限操作 | 消费面 scope 不足，或目标游戏账号不归属令牌用户 |
| `90003` | 请求的权限范围未授权 | 签发时未提供任何权限，或 `scope` 包含不可自助签发的权限（含 `all`） |
| `90014` | 客户端未开通直连认证能力 | 全部 `/oauth2/pat` 管理接口的准入失败（签发、列表、单条撤销、全部撤销） |
| `90009` | OAuth 令牌无效 | 迁移完成后旧令牌再打 `/oauth2/userinfo`（预期行为，不是故障） |
| `90018` | 游戏令牌重复 | 同一用户在该应用下已有对应档案和单项权限的有效 PAT |
| `90019` | 原令牌不可重置 | ID 不存在、不属于当前用户、已过期、已撤销或已重置 |

> 无效 PAT 统一返回 `80001`，**不区分**「不存在」「已过期」「格式错误」，避免泄露令牌状态。

## 4. 全链路明文：业务取舍与安全要求

PAT **不做摘要**。`tlc_pat.token` 保存令牌明文本身，Redis 预留键（阶段二启用时）用明文，迁移写入用明文，用户侧与应用侧列表都返回完整明文。换取的是：令牌随时可回看、旧令牌无感迁移、消费端一次精确匹配、校验与吊销口径统一。

代价是整条链路都成为敏感数据源，调用方需配合：

- 所有 PAT 相关请求**必须走 TLS**；凭证不得写入 URL、日志、异常上报、监控与前端埋点。
- 列表响应体含完整凭证，前端不要把整个响应打到控制台/埋点，也不要缓存到 localStorage 之外的共享位置。
- 服务端侧配套：数据库账号最小权限、备份加密、库表 `token` 列 `utf8mb4_bin`（不让 general_ci 折叠 hex 大小写）、日志/异常不落明文。
- 令牌泄露后没有「临时禁用」状态，只能 `revoke`（删行）后立即重新签发。

## 5. 用户自助管理面（`/user/pat/**`，登录会话鉴权）

### 5.1 签发 `POST /user/pat`

| 字段 | 必填 | 约束 | 说明 |
| --- | --- | --- | --- |
| `name` | 是 | 去空白后非空、≤ 50 字符 | 用途名称，便于在列表里辨认 |
| `expires_in` | 是 | 正整数，上限 `318038400` 秒（10 年零 1 个月） | 有效期（秒），签发后不可改 |
| `scope` | 是 | ≤ 256 字符，至少一个权限标识，多个用英文逗号分隔 | 从系统可自助范围中选择，例如 `gama-data.read,gama-data.write`。缺失、空白、只含分隔符或包含不可自助签发的权限时返回 `90003` |
| `client_id` | 否 | 留空或 `this_land_cloud` | PAT 只承载个人令牌，传其它值返回 `10001` |
| `payload` | 否 | 必须是 JSON object，序列化后 ≤ 4KB | 自定义结构 `PatPayload`；**所有字段均可为空**，可传 `{}` 或只填部分。消费端使用 `game_uid` 定位账号，终末地另用 `server_id` 定位服务器 |

**payload 是固定结构的实体，不是任意 KV**：DB 里仍存 JSON 文本，读取时才反序列化成 `PatPayload`。JSON 里未定义的键会被静默忽略，实体里未提供的字段保持 `null`；因此列表与签发响应只回传已定义字段。当前字段：

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `game_code` | string / null | 默认档案所属游戏，接受别名 `gameCode`。仅允许 `Arknights` 和 `Arknights:Endfield`，大小写及冒号须完全一致。其他字符串返回 `10002` |
| `game_uid` | string / null | 明日方舟游戏账号 UID、个人存档完整 UID 或终末地角色 `roleId`，可空。也接受驼峰别名 `gameUid` |
| `game_name` | string / null | 游戏名称，可空；当前不参与鉴权与取数，仅随签发与列表透传；也接受驼峰别名 `gameName` |
| `server_id` | string / null | 终末地服务器 ID，也接受驼峰别名 `serverId`；读取时 trim，省略或空白按 `""` 精确定位，不自动选择其它服务器；明日方舟接口忽略此字段 |
| `source` | string / null | 读取明日方舟干员时，精确等于 `skland` 表示森空岛账号。其他值或省略时读取本人个人存档，`game_uid` 填完整存档 UID |

游戏读写权限覆盖全部游戏。`game_code` 仅用于默认档案选择、判重和删除联动，不限制或授予权限。请求显式指定目标时优先使用请求参数。游戏不匹配时忽略整个 payload，未填写 `game_code` 的通用 PAT 仍按原规则取数。上传目标取自请求体。

签发时可以省略 payload 或传 `{}`，两者均存为 SQL `NULL`。单独填写 `game_name`、`source` 或 `server_id` 时仍会保存 payload。读取接口选用该 payload 时，需要填写有效的 `game_uid`。

读取接口使用 payload 时会对 `game_uid` 去掉首尾空白，缺失或为空白返回 `10002`。字段类型为 `String`，Jackson 会把整数、布尔值和浮点数转换成字符串，随后由业务服务校验格式及归属。对象或数组在请求绑定阶段返回 `10001`。已签发令牌的 payload 需通过撤销并重签更换，明日方舟和终末地均可通过查询参数为本次读取选择其他已绑定档案。

**游戏预设的重复签发规则**

`POST /user/pat` 和 `POST /oauth2/pat` 共用以下规则。普通游戏 Token 是 PAT 的参数预设，无独立渠道。自定义签发的参数符合下表时同样判重。

| `payload.game_code` | 档案如何匹配 |
| --- | --- |
| `Arknights` | `game_uid` 与账号类型相同。仅 `source=skland` 属于森空岛，其余按完整个人存档 UID 匹配 |
| `Arknights:Endfield` | `game_uid` 和 `server_id` 均相同。服务器缺省或空白按空串精确匹配 |

同一用户、同一 `client_id`、同一游戏及档案、同一单项权限（`gama-data.read` 或 `gama-data.write`）已有有效 PAT 时，返回 `90018`。UID 和服务器去除首尾空白后区分大小写。读写分别计数。名称、游戏展示名和有效期不影响判重。多权限、未标注游戏、无有效 `game_uid` 的 PAT 不占名额。过期和撤销后可以重新签发。已有重复记录不自动撤销。

请求示例：

```json
{
  "name": "干员数据同步脚本",
  "expires_in": 2592000,
  "scope": "gama-data.read",
  "payload": { "game_code": "Arknights", "game_uid": "12345678", "game_name": "明日方舟", "source": "skland" }
}
```

响应 `data`（`PatIssueVO`）：

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `id` | long | 记录主键，撤销按它定位 |
| `token` | string | **令牌明文**（72 字符） |
| `tokenPrefix` | string | 令牌前 12 位，仅用于辨认 |
| `name` / `clientId` / `scope` / `expiresIn` | — | 本次签发参数 |
| `expireTime` | datetime | 到期时间 |
| `payload` | `PatPayload` / 省略 | 结构化对象（未知键忽略、缺失字段为 null）；为 `null` 时字段省略 |
| `createdAt` | datetime | 签发时间 |

```json
{ "code": 200, "msg": "操作成功", "data": {
  "id": 21, "token": "tlc_pat_<64位hex>", "tokenPrefix": "tlc_pat_012",
  "name": "干员数据同步脚本", "clientId": "this_land_cloud",
  "scope": "gama-data.read", "expiresIn": 2592000,
  "expireTime": "2026-12-18T15:00:00",
  "payload": {"game_code": "Arknights", "game_uid": "12345678", "game_name": "明日方舟", "source": "skland"},
  "createdAt": "2026-11-18T15:00:00" } }
```

### 5.2 列表 `GET /user/pat/list`

返回本人全部 PAT（含已过期记录），按签发时间倒序。每项字段：

| 字段 | 说明 |
| --- | --- |
| `id` / `name` / `clientId` / `scope` / `expiresIn` / `expireTime` / `createdAt` | 同签发响应 |
| `token` | **完整令牌明文**（新令牌 72 字符 / 迁移旧令牌 64 位 hex） |
| `tokenPrefix` | 前 12 位 |
| `payload` | `PatPayload` 对象；只含已定义字段，未知键被忽略、缺失字段为 `null`；旧令牌为 `null` |
| `lastUsedAt` | 阶段一恒为 `null`（消费端暂不回写使用时间） |
| `expiresInSeconds` | 剩余有效期（秒），≤ 0 即已过期 |

> 表中不设独立来源字段：新签发令牌固定带 `tlc_pat_` 前缀（用户自助签发 `clientId=this_land_cloud`，应用侧签发为应用 ID），迁移来的旧令牌是纯 64 位 hex 且 `payload=null`，据此即可区分两代。

### 5.3 撤销 `POST /user/pat/revoke`

```json
{ "id": 21 }
```

按 `id + uid` 物理删行，**幂等**：id 不存在或不是本人的记录，返回成功但不删任何行。响应 `data` 为 `null`。

### 5.4 全撤销 `POST /user/pat/revoke-all`

无请求体，删除本人名下全部 PAT。响应 `data` 为 `null`。

> 账号侧安全事件（改密、删除 OAuth 应用）**不联动** PAT，需要用户自助调用本接口。
### 5.5 原子重置 `POST /user/pat/reset`

使用登录会话，提交原 PAT 的记录 ID。

```json
{"id": 123}
```

- 只能重置本人的有效 PAT，包括直连应用签发的 PAT。接口保留原应用、名称、权限和完整 payload。所有 PAT 从重置时起重新计算原签发时长 `expiresIn`。
- 成功返回与 5.1 相同的签发结果，包含新 `id` 和新 `token`。旧令牌立即失效。重置只替换指定记录，其他令牌保持不变。
- 事务失败保留旧令牌。同一旧 ID 只能成功一次，重复请求或目标不可用返回 `90019`。响应丢失时刷新列表确认结果。
- 前端重置时直接调用此接口。先签发相同预设会收到 `90018`，无需另发撤销请求。

### 5.6 删除终末地档案时的关联撤销

用户通过 [删除游戏档案](../user/终末地玩家数据接口文档.md#24-删除游戏档案) 解除绑定时，服务端按第 5 节的游戏预设匹配规则，撤销本人所有应用下该角色、该服且标注 `Arknights:Endfield` 的单项 `gama-data.read` 和 `gama-data.write` 令牌，包括历史重复记录。无论是否还有其他绑定用户，均只处理本人的令牌。多权限、未标注游戏和其他目标的令牌保留。仍具备写权限的应用可以重新上传数据。删除失败时令牌撤销一同回滚。

## 6. 应用视角管理面（`/oauth2/pat/**`）

全部接口仅限直连应用调用，功能与 user 侧一致：签发、查看当前用户全部 PAT、撤销单条、全部撤销。`/list`、`/revoke`、`/revoke-all` 走 access_token 鉴权；根路径 `POST /oauth2/pat` 凭请求体 refresh_token 签发（见 6.1）。

准入条件：客户端启用、已审批且 `direct_auth_enabled=1`；未开通直连认证返回 `90014`。列表/吊销的 `uid` 与 `clientId` 均取自 access_token，调用方无法伪造；签发的 `uid` 与 `clientId` 取自 refresh_token 记录，同样无法伪造。列表与吊销均支持当前用户跨应用的 PAT，`clientId` 仅用于准入校验；签发归属仍为 refresh_token 所属应用。

### 6.1 签发 `POST /oauth2/pat`

游戏预设按 5.1 的规则判重，应用身份取自已验证的 refresh_token。直连应用跨应用查看和撤销同一用户 PAT 的规则保持不变。

**凭证**：请求体的 `refresh_token`。本端点不经过 access_token 拦截器（`WebConfig` 用 `excludePathPatterns("/oauth2/pat")` 精确排除根路径），属自带协议级认证的端点。refresh_token **不消费、不轮转**，签出 PAT 后原凭证继续有效。

请求体（`PatIssueByRefreshRequest`）：

| 字段 | 必填 | 约束 |
| --- | --- | --- |
| `refresh_token` | 是 | 有效的 OAuth refresh_token 明文；无效/已过期返回 `90009` |
| `name` | 是 | 同 5.1，≤ 50 字符 |
| `expires_in` | 是 | 同 5.1，上限 10 年零 1 个月 |
| `scope` | 是 | 与用户侧一致，至少选择一个系统可自助签发的权限，多个用英文逗号分隔。取值不受 refresh_token 自身 scope 限制。未提供任何权限或包含不可自助签发的权限时返回 `90003` |
| `payload` | 否 | 同 5.1 的 `PatPayload`，所有字段可空，`game_uid` 规则一致 |

**不接受 `client_id`**：目标应用由凭证自身决定，服务端把 refresh_token 记录里的 `clientId` 写入 `tlc_pat.client_id`。这样签出的 PAT 能被 `/oauth2/pat/list` 列出、被 `/oauth2/pat/revoke` 吊销，用户侧 `/user/pat/list` 同样可见。响应结构与 5.1 的 `PatIssueVO` 完全一致，仅 `clientId` 是应用 ID 而非 `this_land_cloud`。

请求示例：

```json
{
  "refresh_token": "<OAuth refresh_token 明文>",
  "name": "服务端同步任务",
  "expires_in": 31536000,
  "scope": "gama-data.read",
  "payload": { "game_code": "Arknights", "game_uid": "12345678", "game_name": "明日方舟" }
}
```

其它约束：签发准入与列表/吊销一致（`direct_auth_enabled=1`，否则 `90014`）；客户端未启用/未审批按 `90001`/`90013`；请求体含长期凭证，须走 TLS 且不得写入访问日志、监控与前端埋点。

### 6.2 列表 `GET /oauth2/pat/list`

返回当前登录用户的全部 PAT，结构与 5.2 完全一致（同样含完整 `token` 明文、含已过期记录，按签发时间倒序）。仅按 access_token 解析出的 `uid` 过滤，包含用户自助签发和其它应用签发的 PAT，不返回其它用户的记录。

调用应用仍须启用、已审批且 `direct_auth_enabled=1`；access_token 中的 `clientId` 仅用于准入校验，不参与列表过滤。不接受调用方通过请求参数指定用户或应用。单条撤销和全部撤销同样支持跨应用，始终限定为当前用户的 PAT。

### 6.3 撤销 `POST /oauth2/pat/revoke`

与 user 侧一样，可以使用列表项的 id 撤销：

```json
{ "id": 21 }
```

也保留按明文撤销的用法：

```json
{ "token": "<PAT明文>" }
```

| 字段 | 必填 | 约束 |
| --- | --- | --- |
| `id` | 与 token 二选一 | PAT 记录主键，与 user 侧一致 |
| `token` | 与 id 二选一 | 非空白、≤ 128 字符 |

服务端按 `uid + id` 或 `uid + token` 精确删除（token 在控制器入口 `trim()`，服务层只做精确匹配），**幂等**，不存在、已撤销或不属于当前用户时仍返回成功。两个字段都不传、同时传入或 token 为空白返回 HTTP 400、`code=10002`。已开通直连认证的应用可撤销当前用户跨应用的 PAT，包含用户自助签发和其它应用签发的令牌；不能撤销其它用户的 PAT。`clientId` 仅用于准入校验，不作为删除条件。

### 6.4 全部撤销 `POST /oauth2/pat/revoke-all`

无需请求体，使用 `Authorization: Bearer <access_token>`。与 `POST /user/pat/revoke-all` 一致，仅按认证凭证中的 uid 删除当前用户全部 PAT（跨应用，包含已过期记录），幂等。调用应用须启用、已审批且 `direct_auth_enabled=1`；用户与客户端身份均不接受请求参数覆盖。

## 7. 消费面：用 PAT 读写游戏数据

### 7.1 `GET /pat/ak-accounts/operators`

- 鉴权要求有效 PAT 持有 `gama-data.read` 或 `all`。
- 查询参数 `akUid` 和 `source` 可一起省略。显式查询时，两者均须非空，取值来自账号列表 `GET /pat/ak-accounts`。
- 响应：`Result<OperatorListVO>`，与 `GET /oauth2/ak-accounts/operators` **逐字段一致**，共用同一取数服务；`Cache-Control: private, no-cache`（只允许私人缓存且每次回源校验）。

### 7.2 明日方舟目标账号如何决定

| 优先级 | 目标选择 |
| --- | --- |
| 1. 同时传入 `akUid` 和 `source` | 按参数读取。森空岛传游戏 UID 和 `skland`，个人存档传完整存档 UID 和账号列表返回的来源。 |
| 2. 两个参数都省略且 payload 适用于明日方舟 | 按 `payload.game_uid` 读取。`payload.source` 精确等于 `skland` 时读取森空岛账号，其他值或省略时读取个人存档。 |
| 3. 两个参数都省略且 payload 为空或属于其他游戏 | 读取用户默认来源。未设置或默认来源已失效时，读取最近变更的来源。 |

只传一个参数、任一参数为空白，或选中的 payload 缺少有效的 `game_uid`，返回 `10002`。选中的目标查询失败时直接返回业务错误。所有分支都按 PAT 所属用户校验归属。显式参数允许选择该用户的其他已绑定数据来源。

森空岛显式查询示例为 `GET /pat/ak-accounts/operators?akUid=12345678&source=skland`。相应的 payload 示例为 `{"game_code":"Arknights","game_uid":"12345678","source":"skland"}`。

### 7.3 明日方舟与 OAuth 版的差异速查

| 维度 | `GET /oauth2/ak-accounts/operators` | `GET /pat/ak-accounts/operators` |
| --- | --- | --- |
| 凭证 | access_token（Redis，默认 2 小时） | PAT（库内明文，签发时定有效期） |
| 目标账号 | 必填查询参数 `akUid` 和 `source` | 显式参数优先，其次是 payload，最后是默认来源 |
| 响应结构 | `OperatorListVO` | 完全一致 |
| 缓存头 | `private, no-cache` | 完全一致 |

### 7.4 `GET /pat/ef-accounts/player-data`（终末地玩家数据）

- 鉴权要求有效 PAT 持有 `gama-data.read` 或 `all`。
- 新旧令牌均可指定其他已绑定角色，例如 `GET /pat/ef-accounts/player-data?roleId=123456789&serverId=1`。`roleId` 和 `serverId` 须成对传入，角色不能为空，`serverId=` 仅匹配空服务器。单独传参返回 `10002`。`uid` 查询参数无效。
- 省略两个参数且 payload 适用于终末地时使用 `payload.game_uid` 和 `payload.server_id`。选中的 payload 缺少有效 `game_uid` 返回 `10002`。显式目标或 payload 目标均要求当前用户已导入对应角色和服务器的玩家数据，未导入或仅有寻访绑定时返回 `80008`，不自动切换角色或服务器。
- 两个参数均省略且没有 payload 时，读取当前用户已导入玩家数据的角色中最近保存的玩家数据。同一保存时间按角色、服务器升序选择，无可用数据返回 `10002`。
- 响应：`Result<EfPlayerDataVO>`，字段为 `roleId`、`serverId`、`playerData`（JSON 对象）、`updateTime`；与 `GET /oauth2/ef-accounts/player-data` 一致，共用 `EfPlayerDataService#getPlayerData`。绑定存在但数据行缺失时返回成功、`data=null`。缓存头为 `Cache-Control: private, no-cache`。
- 角色 ID 最多 32 位可见 ASCII 字符，服务器 ID 最多 16 位可见 ASCII 字符，非法返回 `10002`。payload 缺少服务器时按空串定位，可显式传入完整目标选择其他服务器。

签发示例（使用会话凭证调用 `POST /user/pat`，或按 6.1 使用 refresh_token 调用 `POST /oauth2/pat`）：

```json
{
  "name": "终末地数据同步",
  "expires_in": 2592000,
  "scope": "gama-data.read",
  "payload": {
    "game_code": "Arknights:Endfield",
    "game_uid": "123456789",
    "server_id": "1",
    "game_name": "终末地",
    "source": "script"
  }
}
```

读取示例：

```bash
curl https://<host>/pat/ef-accounts/player-data \
  -H 'Authorization: Bearer <PAT明文>'
```

`game_name` 与 `source` 仍为展示信息，游戏读取权限由 scope 决定。PAT 数据上传见 7.6，角色列表见 7.7。

### 7.5 `POST /pat/ak-accounts/operators/save`（上传明日方舟干员数据）

```http
POST /pat/ak-accounts/operators/save
Content-Type: application/json
Authorization: Bearer <PAT明文>
```

- 鉴权要求有效 PAT 持有 `gama-data.write` 或 `all`。
- 请求体、响应与保存逻辑和 `POST /oauth2/ak-accounts/operators/save` 一致，共用 `OperatorSaveRequest`、`OperatorSaveResultVO` 与 `AkAccountService#saveOperators`；完整字段见 [OAuth 游戏数据接口文档第 5 节](../oauth/OAuth游戏数据接口文档.md#5-保存角色信息与干员数据)。
- 请求体必填非空白 `source` 和非空 `operators`。写入目标按请求体选择，用户身份取自 PAT。新旧 PAT 及无 payload 的 PAT 均可上传。
- 完整请求体最多 10 MiB（含转义及空白）。干员最多 1,000 条，物品最多 3,000 条，皮肤最多 2,000 条。超过任一上限返回 HTTP 200、`10002`，整次拒绝，不写入或截断数据。皮肤按完整集合对齐，请勿拆批上传。
- 明日方舟与终末地共享单实例上传名额，队列已满或等待超时返回 `30008`，请稍后重试。
- `source=skland` 时，`playerInfo.akUid` 指定目标游戏账号，首次上传会建立绑定。此分支可保存物品、皮肤和 `playerData`，并按游戏账号限流。
- 其他非空白 `source` 使用 `subaccountInfo.subaccountUid`，目标必须是 PAT 用户已创建的个人存档。此分支只保存干员，非空 `items`、`skins` 或 `playerData` 会返回 `10002`。
- `operators[].favorPercent` 为信赖百分比（0~255）。省略、`null` 或空字符串在更新时保留已有信赖，新增默认 0。明确传 0 可清零，查询从 `items[].favorPercent` 读取。
- 干员按 ID 增量保存。`owned` 省略时森空岛按 `1`，个人存档按 `0`。

森空岛请求示例（`playerInfo.akUid` 可以与 PAT 的 `payload.game_uid` 不同）：

```json
{
  "source": "skland",
  "playerInfo": {
    "akUid": "123456789",
    "channelName": "官服",
    "nickName": "博士"
  },
  "operators": [
    { "id": "char_002_amiya", "owned": 1, "level": 80, "evolvePhase": 2 }
  ]
}
```

成功响应：

```json
{
  "code": 200,
  "msg": "操作成功",
  "data": { "createdCount": 1, "updatedCount": 0, "unchangedCount": 0 }
}
```

缺失、无效或已过期的 PAT 返回 `80001`，权限不足或存档不属于 PAT 用户返回 `80008`。请求体字段校验失败返回 HTTP 400、`10002`。存档不存在或保存服务发现重复 ID 等参数错误返回 `10002`。同一森空岛账号 2 秒内重复上传返回 `30006`，限流服务不可用返回 `40003`，保存冲突重试耗尽返回 `40004`，与 OAuth 版共用处理逻辑。

### 7.6 `POST /pat/ef-accounts/player-data/save`（上传终末地玩家数据）

```http
POST /pat/ef-accounts/player-data/save
Content-Type: application/json
Authorization: Bearer <PAT明文>
```

- 鉴权要求有效 PAT 持有 `gama-data.write` 或 `all`。
- 请求体、响应与保存逻辑和 `POST /oauth2/ef-accounts/player-data/save` 一致，共用 `EfPlayerDataSaveRequest`、`EfPlayerDataSaveResultVO` 与 `EfPlayerDataService#savePlayerData`。完整字段见 [OAuth 终末地数据接口文档第 2.3 节](../oauth/OAuth终末地数据接口文档.md#23-保存玩家数据)。
- **写入不限 PAT 绑定角色或服务器**：目标取自请求体 `roleId` + `serverId`，不核对 payload，新 PAT 无 payload 也可上传；已迁入 `tlc_pat` 的旧 64 位 hex 令牌同样支持，均须有效且具备写权限。
- 用户身份始终取自 PAT，不接受请求参数或请求体覆盖。无需预先绑定目标角色，首次上传自动为当前用户建立绑定。
- 请求体顶层的 `roleId` 和 `serverId` 均必填，分别最多 32 和 16 位可见 ASCII 字符。`serverId` 缺失、为 `null`、空串或纯空白时返回 HTTP 400、`code=10002`。不会从 PAT 的 payload 或玩家快照补齐服务器。
- `playerData` 必须是 JSON 对象，服务端序列化后按 UTF-8 计不超过 2 MiB（2,097,152 字节）。同一角色与服务器的数据整份覆盖，不做字段级合并。`serverType` / `serverName` 可选，最多 64 字符，省略或 null 沿用已有展示信息，空串表示清空。
- 若 `playerData` 顶层或其 `base` 提供了 `roleId` 或 `serverId`，对应值须与请求顶层字段一致。快照中的 ID 可以是字符串或整数，缺省或传 JSON `null` 时跳过该字段。身份冲突返回 `10002`，并指出冲突字段。
- 完整请求体（含外层字段、转义和空白）上限为 2,101,248 字节，分块上传同样受限，超限返回 `10002`。两款游戏的用户会话、OAuth 和 PAT 入口共用单实例上传名额，等待队列已满或等待超时返回 `30008`，请稍后重试。
- 事务与限流沿用同一服务：同一 `roleId + serverId` 2 秒内最多一次上传，所有用户及上传入口共享名额。

请求示例（角色和服务器可以与 PAT payload 不同）：

```json
{
  "roleId": "123456789",
  "serverId": "1",
  "serverType": "official",
  "serverName": "官服",
  "playerData": {
    "base": { "roleId": "123456789", "level": 60 },
    "chars": []
  }
}
```

成功响应：

```json
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "roleId": "123456789",
    "serverId": "1",
    "updateTime": "2026-11-19T20:00:00"
  }
}
```

凭证缺失、无效或已过期返回 `80001`，权限不足返回 `80008`。Bean Validation 字段校验失败返回 HTTP 400、`10002`。角色或服务器标识非法、快照身份与目标不一致、`playerData` 非对象、快照或完整请求体超限均返回 `10002`。同一角色上传过频返回 `30006`，上传繁忙返回 `30008`，限流设施不可用返回 `40003`。

### 7.7 账号和角色列表

下表各接口与对应的 OAuth 接口使用相同的请求参数、响应和业务校验。将路径首段 `/oauth2` 改为 `/pat`，并使用 `Authorization: Bearer <PAT明文>`。用户身份取自 PAT，数据归属由对应业务服务校验。

| 方法 | 路径 | 必需 scope | 请求参数 |
| --- | --- | --- | --- |
| GET | `/pat/ak-accounts` | `gama-data.read` | 无，列出已绑定账号和个人存档 |
| GET | `/pat/ef-accounts` | `gama-data.read` | 无，列出已绑定角色 |

`gama-data.read` 覆盖两款游戏的读取权限。字段、示例与错误码见 [OAuth 游戏数据接口文档](../oauth/OAuth游戏数据接口文档.md)和 [OAuth 终末地数据接口文档](../oauth/OAuth终末地数据接口文档.md)。

## 8. 已迁移旧令牌的消费

一次性内部迁移端点 `GET /internal/pat-migration/run` 已于 2026-11-19 下线，Controller、迁移服务、结果对象、旧表实体/Mapper 与迁移专用批量写入逻辑均已删除。该地址不再提供接口，不能再次触发搬迁或 Redis 清理。

已经写入 `tlc_pat` 的旧令牌继续按 PAT 校验，明文保持不变、`payload=null`，以无前缀的 64 位 hex 形态识别；消费端的旧令牌兼容逻辑保留。

- 旧令牌应调用 `/pat/**`；明日方舟干员数据使用 `/pat/ak-accounts/operators`，终末地玩家数据使用 `/pat/ef-accounts/player-data`。
- 已迁移旧令牌不能再调用 `/oauth2/**`，旧链路返回 `90009` 属于预期行为。
- 本次下线只移除应用代码，未操作已有数据库中的旧表或令牌数据。

## 9. 其它约束

- PAT 的 `scope` 是**签发时快照**，用户后续调整应用授权不会回溯到已签发的令牌；需要变更权限请撤销后重新签发。
- 撤销 = 物理删行，没有软删、墓碑或禁用状态；生效即时。
- `POST /oauth2/pat` 是 `/oauth2/**` 认证域里唯一的协议级例外：不带 access_token，凭请求体 refresh_token 签发；`WebConfig` 只排除根路径，`/list`、`/revoke`、`/revoke-all` 受 access_token 保护。四个管理接口都校验直连应用准入，签发权限与 user 侧一致。
- 阶段一不启用 Redis 校验缓存，每次消费请求按明文查一次库；阶段二若启用 `tlc:pat:*` 缓存，Redis 也需按敏感数据源管理。
- 已有库升级**不能重跑** `db/schema-user.sql`（含 `DROP TABLE IF EXISTS`），需走增量 DDL；本次删除 `tlc_pat.source` 列同样需单独对已有库执行增量变更。
- 旧 6 端点已于 2026-11-19 直接下线（删除，非 410），对应关系见 2.4；**前端若仍调旧地址会 404**，须先切到 `/user/pat/**`、`/oauth2/pat/**`。
- 尚未实现的工作包括前端切换验证、旧表导出删除、`last_used_at` 回写、家族索引成员改写及撤销应用授权时联动清理迁移来的 PAT。[未完成工作](PAT整体架构.md#12-未完成工作)
