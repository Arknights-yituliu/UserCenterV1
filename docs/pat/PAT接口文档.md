# PAT（个人访问令牌）接口文档

> 名称兼容：示例统一使用 `TCL-Token`、`TCL-Client-Id`、`tcl_ticket`；对应入口仍接受旧名称 `UC-Token`、`UC-Client-Id`、`uc_ticket`。同一项新旧名称同时提供且非空值不一致时返回 `10001`；令牌解析仍优先使用 `Authorization: Bearer`。此说明不新增端点的认证要求，也不改变归档接口的历史状态。

> 面向调用方：本系统自有前端、已开通直连认证的应用后端、以及需要用长期凭证读写游戏数据的脚本或服务。
> 存储、迁移和消费端链路见 [PAT 整体架构](PAT整体架构.md)，接口总览见 [API 文档](../API.md)。
> 2027-01-01 已指定档案的 PAT 只能读取该档案。未指定档案的 PAT 按读取权限获取当前游戏最新档案，不能写入。

## 1. 快速上手

三步即可用 PAT 读数据：

```bash
# 1. 用登录会话签发一枚 PAT（记得在 payload 里指定要读的游戏账号）
curl -X POST https://<host>/user/pat \
  -H 'Content-Type: application/json' \
  -H 'Authorization: Bearer <会话token>' \
  -d '{"name":"我的脚本","expires_in":2592000,"scope":"gama-data.read","payload":{"game_code":"Arknights","game_uid":"12345678","game_name":"明日方舟","source":"skland"}}'
# 响应 data.token 就是明文令牌，游戏 PAT 形如 tlc_pat_<64位hex>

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

### 2.2 令牌格式

客户端应完整保存并原样传递凭证。游戏访问范围由权限和 `payload` 中的档案共同决定。

| 代际 | 形态 | 来源 | 终末地玩家数据读取 |
| --- | --- | --- | --- |
| 带前缀的 PAT | `tlc_pat_` + 64 位小写 hex，共 **72 字符** | 用户或直连应用签发 | 固定授权角色和服务器，未指定档案时只读最新角色 |
| 迁移旧令牌 | 纯 **64 位小写 hex**，无前缀 | 从旧表迁移 | 遵循相同读取规则 |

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
| `POST /user/oauth/custom-tokens` | 用登录会话换一个长有效期 access_token | `POST /user/pat` | 新端点签发的是 **PAT**（`tlc_pat_` 前缀），不是 access_token；消费面从 `/oauth2/**` 换成 `/pat/**`；`name` 仍必填、`expires_in` 上限不变，游戏权限须提供 `payload`（`game_uid` 决定读谁的干员数据） |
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
| `10002` | 参数校验失败 | 签发时缺少本人有效档案、请求体校验失败，或动态读取时没有可用档案 |
| `80001` | 未登录或登录已失效 | 消费面 PAT 缺失、格式不符、查不到或已过期；管理面会话/access_token 失效 |
| `80008` | 无权限操作 | 消费面 scope 不足，或目标游戏账号不归属令牌用户 |
| `90003` | 请求的权限范围未授权 | 签发时未选择权限，或签发、重置时包含游戏读写之外的权限（含 `all`） |
| `90014` | 客户端未开通直连认证能力 | 全部 `/oauth2/pat` 管理接口的准入失败（签发、列表、单条撤销、全部撤销） |
| `90009` | OAuth 令牌无效 | 迁移完成后旧令牌再打 `/oauth2/userinfo`（预期行为，不是故障） |
| `90019` | 原令牌不可重置 | ID 不存在、不属于当前用户、已过期、已撤销或已重置 |
| `90020` | 该 Token 无权访问此档案 | 跨游戏、档案不匹配、绑定失效或单档案授权信息异常 |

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
| `scope` | 是 | ≤ 256 字符，至少一个权限标识，多个用英文逗号分隔 | 只允许 `gama-data.read`（读）、`gama-data.write`（写）或两者组合，读写互不包含。未选择权限或混入任何其他权限（包括资料、配置和 `all`）时整单返回 `90003`，不签发令牌 |
| `client_id` | 否 | 留空或 `this_land_cloud` | PAT 只承载个人令牌，传其它值返回 `10001` |
| `payload` | 是 | JSON 对象，序列化后 ≤ 4KB | 见下方档案要求 |

**payload 是固定结构的实体，不是任意 KV**：DB 里仍存 JSON 文本，读取时才反序列化成 `PatPayload`。JSON 里未定义的键会被静默忽略，实体里未提供的字段保持 `null`；因此列表与签发响应只回传已定义字段。当前字段：

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `game_code` | string | 授权档案所属游戏，接受别名 `gameCode`。仅允许 `Arknights` 和 `Arknights:Endfield`，大小写及冒号须完全一致。其他字符串返回 `10002` |
| `game_uid` | string | 明日方舟游戏账号 UID、个人存档完整 UID 或终末地角色 `roleId`，游戏读写必填。也接受驼峰别名 `gameUid` |
| `game_name` | string / null | 游戏名称，可空；当前不参与鉴权与取数，仅随签发与列表透传；也接受驼峰别名 `gameName` |
| `server_id` | string / null | 终末地服务器 ID，也接受驼峰别名 `serverId`；去除首尾空白后须有值；明日方舟接口忽略此字段 |
| `source` | string / null | 读取明日方舟干员时，精确等于 `skland` 表示森空岛账号。其他非空来源必须与本人存档的来源完全匹配，`game_uid` 填完整存档 UID |

游戏 PAT 使用 `game_uid` 和 `server_id` 时去除首尾空白，`source` 使用档案列表原值。读取和列表共用以下规则。

| payload | 可读取的档案 |
| --- | --- |
| 完整指定档案 | 仅限该档案。解绑、删除或目标不符时拒绝，不切换到其他档案 |
| 未配置、空对象或只有展示名 | 每次读取本人在当前游戏下的最新档案 |
| 只有有效的 `game_code` 和可选的展示名 | 仅限指定游戏下的最新档案 |
| 部分定位信息、非法游戏标识或损坏的 JSON | 拒绝访问，返回 `90020` |

须有 `gama-data.read` 或 `all` 权限。查询参数只能核对本次目标，不能另选档案。动态读取不会写回 payload。更新其他档案后，工具下次读到的账号可能改变。写入仍须完整指定档案并具备写权限。

未指定档案的读取规则仅适用于历史令牌。新签发必须绑定档案，更换档案需要重新签发。

**游戏档案和独立签发**

`POST /user/pat` 和 `POST /oauth2/pat` 共用以下规则。签发时须提供一个本人已有的档案。缺少档案、未绑定或标识不匹配均返回 `10002`。未指定档案的历史游戏 PAT 可以按上述规则读取，写入返回 `90020`，重置返回 `90019`。

| `payload.game_code` | 必填字段 |
| --- | --- |
| `Arknights` | `game_uid` 和账号列表返回的 `source` |
| `Arknights:Endfield` | `game_uid` 和非空的 `server_id` |

同一应用、同一档案和相同权限可以签发多枚。每次成功都产生新的记录编号，重置或撤销按编号操作。响应丢失时先核对列表，避免盲目重试。重置保留原权限和 payload。删除或解绑会一并撤销档案匹配的游戏 PAT，包括组合权限。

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
  "id": 21, "token": "tlc_pat_<64位hex>", "tokenPrefix": "tlc_pat_0123",
  "name": "干员数据同步脚本", "clientId": "this_land_cloud",
  "scope": "gama-data.read", "expiresIn": 2592000,
  "expireTime": "2026-12-18T15:00:00",
  "payload": {"game_code": "Arknights", "game_uid": "12345678", "game_name": "明日方舟", "source": "skland"},
  "createdAt": "2026-11-18T15:00:00" } }
```

### 5.2 列表 `GET /user/pat/list`

列表以数组返回。按 `payload` 匹配游戏档案。档案信息不完整的令牌仍可查看和撤销。

返回本人全部 PAT（含已过期记录），按签发时间倒序。每项字段：

| 字段 | 说明 |
| --- | --- |
| `id` / `name` / `clientId` / `scope` / `expiresIn` / `expireTime` / `createdAt` | 同签发响应 |
| `token` | **完整令牌明文**（新令牌 72 字符 / 迁移旧令牌 64 位 hex） |
| `tokenPrefix` | 前 12 位 |
| `payload` | 只返回 `PatPayload` 的已定义字段。未配置、空对象或解析失败时都可能为空。 |
| `gameAccess` | 游戏档案访问规则，`FIXED` 仅限指定档案，`LATEST` 只读最新档案，`UNAVAILABLE` 无法读写。没有游戏权限时为空或省略。 |
| `lastUsedAt` | 最近一次记录到的 PAT 身份验证通过时间，每枚令牌每 5 分钟最多更新一次。空值或缺失表示暂无记录。验证通过后仍可能因权限不足而调用失败。查看列表和复制不计入。 |
| `expiresInSeconds` | 剩余有效期（秒），≤ 0 即已过期 |

两个管理列表（`/user/pat/list`、`/oauth2/pat/list`）都根据已有的权限和档案信息计算 `gameAccess`。只有未指定具体档案且有读取权限的记录能返回 `LATEST`，若指定了游戏则限该游戏。损坏的 JSON、残缺的定位信息、无效游戏代码和未指定档案的只写令牌均返回 `UNAVAILABLE`，仍可撤销。旧服务未返回该字段时，不能仅凭空档案信息认定可读最新档案。

该字段不写入数据库，不校验当前绑定、档案是否存在或令牌有效期。过期状态另看剩余时间，实际访问仍须通过业务接口校验。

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

- 只能重置本人的有效 PAT，包括直连应用签发的 PAT。接口保留原应用、名称、权限和完整 payload。重置成功后，按原签发时长 `expiresIn` 重新计时。
- 历史令牌沿用原验证规则，仍可查看和撤销。含游戏读写之外权限的有效令牌不能重置（`90003`），原令牌和有效期不变。需要游戏权限时请另行签发。
- 成功返回与 5.1 相同的签发结果，包含新 `id` 和新 `token`。旧令牌立即失效。重置只替换指定记录，其他令牌保持不变。
- 事务失败保留旧令牌。同一旧 ID 只能成功一次，重复请求或目标不可用返回 `90019`。响应丢失时刷新列表确认结果。
- 前端重置时直接调用此接口。另行签发同权限令牌不会让旧令牌失效。

### 5.6 删除或解绑档案时的关联撤销

删除或解绑时，撤销本人所有应用下授权目标完全匹配的游戏 PAT，包括历史令牌和组合权限。事务失败时一并回滚。其他账号、来源或服务器的令牌不受影响。

## 6. 应用视角管理面（`/oauth2/pat/**`）

全部接口仅限直连应用调用，功能与 user 侧一致：签发、查看当前用户全部 PAT、撤销单条、全部撤销。`/list`、`/revoke`、`/revoke-all` 走 access_token 鉴权；根路径 `POST /oauth2/pat` 凭请求体 refresh_token 签发（见 6.1）。

准入条件：客户端启用、已审批且 `direct_auth_enabled=1`；未开通直连认证返回 `90014`。列表/吊销的 `uid` 与 `clientId` 均取自 access_token，调用方无法伪造；签发的 `uid` 与 `clientId` 取自 refresh_token 记录，同样无法伪造。列表与吊销均支持当前用户跨应用的 PAT，`clientId` 仅用于准入校验；签发归属仍为 refresh_token 所属应用。

### 6.1 签发 `POST /oauth2/pat`

游戏档案按 5.1 的规则校验，应用身份取自已验证的 refresh_token。直连应用跨应用查看和撤销同一用户 PAT 的规则保持不变。

**凭证**：请求体的 `refresh_token`。本端点不经过 access_token 拦截器（`WebConfig` 用 `excludePathPatterns("/oauth2/pat")` 精确排除根路径），属自带协议级认证的端点。refresh_token **不消费、不轮转**，签出 PAT 后原凭证继续有效。

请求体（`PatIssueByRefreshRequest`）：

| 字段 | 必填 | 约束 |
| --- | --- | --- |
| `refresh_token` | 是 | 有效的 OAuth refresh_token 明文；无效/已过期返回 `90009` |
| `name` | 是 | 同 5.1，≤ 50 字符 |
| `expires_in` | 是 | 同 5.1，上限 10 年零 1 个月 |
| `scope` | 是 | 与 5.1 一致，仅允许 `gama-data.read`、`gama-data.write` 或两者组合，不受 refresh_token 自身 scope 限制。未选或混入其他权限时返回 `90003` |
| `payload` | 是 | 档案要求同 5.1 |

**不接受 `client_id`**：目标应用由凭证自身决定，服务端把 refresh_token 记录里的 `clientId` 写入 `tlc_pat.client_id`。这样签出的 PAT 能被 `/oauth2/pat/list` 列出、被 `/oauth2/pat/revoke` 吊销，用户侧 `/user/pat/list` 同样可见。响应结构与 5.1 的 `PatIssueVO` 完全一致，仅 `clientId` 是应用 ID 而非 `this_land_cloud`。

请求示例：

```json
{
  "refresh_token": "<OAuth refresh_token 明文>",
  "name": "服务端同步任务",
  "expires_in": 31536000,
  "scope": "gama-data.read",
  "payload": { "game_code": "Arknights", "game_uid": "12345678", "game_name": "明日方舟", "source": "skland" }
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

指定档案时只读该账号及来源。未指定档案时，比较本人森空岛账号和个人存档的更新时间，时间相同按 UID 和来源升序选择。忽略默认档案的置顶顺序。`akUid` 和 `source` 可同时省略，传入时须完整匹配本次目标，否则返回 `90020`。

森空岛显式查询示例为 `GET /pat/ak-accounts/operators?akUid=12345678&source=skland`。相应的 payload 示例为 `{"game_code":"Arknights","game_uid":"12345678","source":"skland"}`。

### 7.3 明日方舟与 OAuth 版的差异速查

| 维度 | `GET /oauth2/ak-accounts/operators` | `GET /pat/ak-accounts/operators` |
| --- | --- | --- |
| 凭证 | access_token（Redis，默认 2 小时） | PAT（库内明文，签发时定有效期） |
| 目标账号 | 必填查询参数 `akUid` 和 `source` | 读取指定档案或本人最新档案，显式目标须与本次选档一致 |
| 响应结构 | `OperatorListVO` | 完全一致 |
| 缓存头 | `private, no-cache` | 完全一致 |

### 7.4 `GET /pat/ef-accounts/player-data`（终末地玩家数据）

- 鉴权要求有效 PAT 持有 `gama-data.read` 或 `all`。
- 指定档案时只读授权角色和服务器。未指定档案时按玩家数据保存时间选最新角色，时间相同按角色 ID、服务器 ID 升序选择。跳过缺少服务器、没有玩家数据或仅导入寻访的角色。`roleId` 和 `serverId` 可以一起省略，显式传入时须与本次目标匹配，否则返回 `90020`。
- 响应：`Result<EfPlayerDataVO>`，字段为 `roleId`、`serverId`、`playerData`（JSON 对象）、`updateTime`；与 `GET /oauth2/ef-accounts/player-data` 一致，共用 `EfPlayerDataService#getPlayerData`。绑定存在但数据行缺失时返回成功、`data=null`。缓存头为 `Cache-Control: private, no-cache`。
- 角色 ID 最多 32 位可见 ASCII 字符，服务器 ID 最多 16 位可见 ASCII 字符，非法返回 `10002`。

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
- 请求体必填非空白 `source` 和非空 `operators`。用户身份取自 PAT。单档案 PAT 的来源和实际写入 UID 必须与授权目标完全一致，保存时再次校验绑定。
- 完整请求体最多 10 MiB（含转义及空白）。干员最多 1,000 条，物品最多 3,000 条，皮肤最多 2,000 条。超过任一上限返回 HTTP 200、`10002`，整次拒绝，不写入或截断数据。皮肤按完整集合对齐，请勿拆批上传。
- 明日方舟与终末地共享单实例上传名额，队列已满或等待超时返回 `30008`，请稍后重试。
- `source=skland` 时，`playerInfo.akUid` 指定目标游戏账号，当前用户须已绑定该账号。此分支可保存物品、皮肤和 `playerData`，并按游戏账号限流。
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
- 单档案 PAT 的 `roleId` 与 `serverId` 必须匹配授权目标。写入事务会复核原绑定，禁止自动建立新绑定。用户身份始终取自 PAT。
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

列表只返回指定档案或本次选中的最新档案，最多一条。动态读取时没有可用档案，列表返回空数组，详情返回 `10002`。请求超出游戏限制时返回 `90020`。字段、示例与错误码见 [OAuth 游戏数据接口文档](../oauth/OAuth游戏数据接口文档.md)和 [OAuth 终末地数据接口文档](../oauth/OAuth终末地数据接口文档.md)。

## 8. 已迁移旧令牌的消费

一次性内部迁移端点 `GET /internal/pat-migration/run` 已于 2026-11-19 下线，Controller、迁移服务、结果对象、旧表实体/Mapper 与迁移专用批量写入逻辑均已删除。该地址不再提供接口，不能再次触发搬迁或 Redis 清理。

旧令牌保留原有格式。未指定档案的旧令牌可按读取权限访问当前游戏最新档案。若要固定读取目标或写入，请为本人指定档案另行签发。旧记录仍可查看和撤销。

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
- 尚未实现的工作包括前端切换验证、旧表导出删除、家族索引成员改写及撤销应用授权时联动清理迁移来的 PAT。[未完成工作](PAT整体架构.md#12-未完成工作)
