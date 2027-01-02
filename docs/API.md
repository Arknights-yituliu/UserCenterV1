# UserCenter 项目 API 文档

> 名称兼容：示例统一使用 `TCL-Token`、`TCL-Client-Id`、`tcl_ticket`；对应入口仍接受旧名称 `UC-Token`、`UC-Client-Id`、`uc_ticket`。同一项新旧名称同时提供且非空值不一致时返回 `10001`；令牌解析仍优先使用 `Authorization: Bearer`。此说明不新增端点的认证要求，也不改变归档接口的历史状态。

> 鉴权方式说明：
>
> - **用户会话**：登录后返回的会话 token，请求头携带 `Authorization: Bearer {token}` 或 `TCL-Token: {token}`，由 `UserAuthInterceptor` 校验 Redis 会话（`/user/**`、`/auth/logout`）。
> - **OAuth access_token**：OAuth 授权签发的访问令牌，请求头携带 `Authorization: Bearer {access_token}`（或 `TCL-Token`），由 `OAuthAuthInterceptor` 校验，部分接口额外要求 scope 或直连认证开关。
> - **PAT（个人访问令牌）**：独立于上述两种凭证的第三类凭证，请求头携带 `Authorization: Bearer {PAT}` 或 `TCL-Token: {PAT}`，由 `PatAuthInterceptor` 按**令牌明文**查 `tlc_pat` 校验 `/pat/**`。两代令牌都认：带 `tlc_pat_` 前缀的 72 字符新令牌，以及迁移进来的无前缀 64 位 hex 旧令牌。`/oauth2/**` 链路不认 PAT，PAT 也不能当 access_token 用。
> - **协议级认证**：OAuth 协议端点自带认证（client_id + client_secret、授权码、refresh_token、PKCE、一次性票据等），在服务层校验，不走拦截器。
> - **签名认证**：Ed25519 验签 + 时间窗 + nonce 防重放（仅 `/oauth2/internal/migrate-token`；PAT 迁移端点无鉴权，靠内网隔离）。
> - **访问密钥**：请求参数 `key` 携带明文密钥，服务端只保存其 SHA-256 摘要并做常量时间比对，与后台控制台的校验方式一致；缺失或不匹配返回 `80008 无权限操作`。
>
> **URL 一级前缀即认证域**：`/user/**` 会话、`/oauth2/**` 资源接口使用 access_token、`/pat/**` PAT、`/open/**` 完全公开、`/internal/**` 不对外。PAT 的管理面（签发/列表/重置/撤销）在 `/user/pat/**` 与 `/oauth2/pat/**`，用的是会话或 access_token；`POST /oauth2/pat`、`POST /oauth2/account/send-delete-code` 和 `POST /oauth2/account/delete` 使用请求体的 refresh_token 做协议级认证，不要求 access_token，注销提交额外要求邮箱验证码。只有消费面 `/pat/**` 才把 PAT 当请求凭证。详见 `docs/pat/PAT接口文档.md` 与 [账户注销接口文档](user/账户注销接口文档.md)。

## 一、公开接口（无需鉴权）

| API 路径 | 方法 | 是否鉴权 | 鉴权方式 | 描述 |
|---|---|---|---|---|
| `/` | GET | 否 | - | 根路径健康检查，返回后端启动成功提示，用于部署后验证服务可用。 |
| `/auth/send-code` | POST | 否 | - | 发送邮箱验证码（注册/换绑/重置密码等用途），按 IP 与邮箱限流防滥用。 |
| `/auth/register` | POST | 否 | - | 注册（邮箱+用户名+密码+昵称+验证码），成功后自动登录并返回会话 token。来源客户端经**必填**头 `TCL-Client-Id` 标识（缺失返回 `10001`，不创建账号）。 |
| `/auth/login` | POST | 否 | - | 登录（密码或邮箱验证码两种方式），成功后返回会话 token，前端后续以 Authorization 或 TCL-Token 头携带。须携带**必填**头 `TCL-Client-Id`（缺失或超 64 字符返回 `10001`）。 |
| `/auth/reset-code` | POST | 否 | - | 发送重设密码验证码，发到账号绑定邮箱，无需登录，按 IP 限流。 |
| `/auth/reset-password` | POST | 否 | - | 通过邮箱验证码重设密码，无需登录，成功后踢出该账号全部会话。 |
| `/open/oauth/scopes` | GET | 否 | - | 公开查询系统全部可选 OAuth 权限（code+中文描述），不含元范围 all，无用户数据。 |
| `/open/schedule/{id}` | GET | 否 | - | 按排班表 ID 公开查询完整排班表内容，无需登录，供外部只读访问。 |
| `/open/ak-operator-statistics/result` | GET | 否 | - | 公开查询干员养成数据统计结果，读取离线跑批结果表（每小时 05 分刷新一轮），不触发全表扫描。 |
| `/open/ak-operator-statistics/v2/result` | GET | 否 | - | 干员统计结果 V2：内容与 V1 一致，模组分布字段改用 `equipA`/`equipX`/`equipY`/`equipD`/`equipB`，与源表列名对齐。 |
| `/open/ak-skin-statistics/result` | GET | 是 | 访问密钥（`key` 参数） | 查询皮肤持有统计结果，一行一个皮肤（拥有账号数、参与统计账号总数），读取离线跑批结果表（每小时 10 分刷新一轮），不触发全表扫描。需携带 `?key=明文密钥`，与后台控制台共用同一把密钥。 |

## 二、用户会话鉴权接口（`Authorization: Bearer {token}` 或 `TCL-Token`）

### 认证相关

| API 路径 | 方法 | 是否鉴权 | 鉴权方式 | 描述 |
|---|---|---|---|---|
| `/auth/logout` | POST | 是 | 用户会话 | 登出，删除 Redis 会话使当前 token 立即失效，由 UserAuthInterceptor 统一校验登录态。 |

### 用户资料与设备管理（`/user/**`）

| API 路径 | 方法 | 是否鉴权 | 鉴权方式 | 描述 |
|---|---|---|---|---|
| `/user/profile` | GET | 是 | 用户会话 | 获取当前登录用户的资料（uid、用户名、昵称、头像、邮箱等）。 |
| `/user/admin/check` | GET | 是 | 用户会话 | 校验当前用户是否为平台管理员。只从会话取 UID。成功时 `code=200`，`data` 为布尔值。会话缺失、失效或账户已注销时返回 `80001`。 |
| `/user/account/send-delete-code` | POST | 是 | 用户会话 | 给当前绑定邮箱发送注销专用验证码，不接受指定收件地址。 |
| `/user/account/delete` | POST | 是 | 用户会话 + 邮箱验证码 | 请求体 code 为 6 位数字；校验后保存注销审计，删除用户主记录、游戏绑定并清理登录会话；其他业务记录和游戏数据保留。详见 [账户注销接口文档](user/账户注销接口文档.md)。 |
| `/user/profile/update` | POST | 是 | 用户会话 | 修改昵称或头像。新昵称最多 36 位，原有超长昵称可以保留。只改头像时可省略昵称。 |
| `/user/password` | POST | 是 | 用户会话 | 提交 `oldPassword` 和 `newPassword`（6～32 位），成功后重新登录。无密码账号使用邮箱验证码重置。 |
| `/user/email/bind` | POST | 是 | 用户会话 | 为无邮箱账号绑定新邮箱，需验证新邮箱所有权（验证码）。 |
| `/user/email/send-change-code` | POST | 是 | 用户会话 | 发送换绑邮箱验证码，发到当前绑定邮箱，按 IP 限流，前端无需传邮箱。 |
| `/user/email/send-new-code` | POST | 是 | 用户会话 | 换绑时提交 `{"email":"new@example.com"}`，服务端确认已绑定邮箱且新旧地址不同（忽略大小写）后按 `email` 用途限流发码。 |
| `/user/email/change` | POST | 是 | 用户会话 | 换绑邮箱，需同时验证旧邮箱与新邮箱的验证码。 |
| `/user/sessions` | GET | 是 | 用户会话 | 查看本人的登录设备，返回 `sessionId`、`current`、`clientId`、`loginTime`。不返回登录凭证。 |
| `/user/sessions/{sessionId}/kick` | POST | 是 | 用户会话 | 传入列表中的会话标识，仅可退出本人的其他设备。当前设备使用普通退出。旧客户端需同步更新，不再接受登录凭证作为路径参数。 |

管理员资格由 `user_admin` 表按 UID 维护，表定义见 [schema-user.sql](../src/main/resources/db/schema-user.sql)。仅当账户未封禁且管理员记录的 `enabled=1` 时，`GET /user/admin/check` 才返回 `data=true`。普通用户、已停用的管理员和被封禁的账户返回 `data=false`。授权变更在下一次请求时生效。

### 用户配置（`/user/config/**`，client_id 取自登录会话）

| API 路径 | 方法 | 是否鉴权 | 鉴权方式 | 描述 |
|---|---|---|---|---|
| `/user/config/save` | POST | 是 | 用户会话 | 保存用户配置：id 为空创建，非空按 id 覆盖更新（无并发控制）。返回配置 id 与内容 hash。 |
| `/user/config/save-if-match` | POST | 是 | 用户会话 | 条件更新配置（save-if-match）：hash 不匹配返回 409 与最新 hash，防止并发覆盖。 |
| `/user/config/quota` | GET | 是 | 用户会话 | 查询当前用户全局配置的配额使用情况（字节数）。 |
| `/user/config/list` | GET | 是 | 用户会话 | 按分类查询当前客户端下的用户配置，可按版本、名称过滤，client_id 取自登录上下文。 |
| `/user/config/delete` | POST | 是 | 用户会话 | 按 id 物理删除用户配置，仅限本人名下。 |

### 用户排班表（`/user/schedule/**`）

| API 路径 | 方法 | 是否鉴权 | 鉴权方式 | 描述 |
|---|---|---|---|---|
| `/user/schedule/save` | POST | 是 | 用户会话 | 保存排班表（创建或覆盖更新），归属当前登录用户。 |
| `/user/schedule/list` | GET | 是 | 用户会话 | 按用户名查询自己的排班表列表，仅能查本人名下排班。 |
| `/user/schedule/delete` | POST | 是 | 用户会话 | 删除自己的排班表，按 id 且校验归属。 |

### 游戏账号与干员数据（`/user/ak-accounts/**`）

| API 路径 | 方法 | 是否鉴权 | 鉴权方式 | 描述 |
|---|---|---|---|---|
| `/user/ak-accounts` | GET | 是 | 用户会话 | 查询可用的游戏数据来源列表（森空岛账号和个人存档，含来源标识，不含干员正文）。 |
| `/user/ak-accounts/note/update` | POST | 是 | 用户会话 | 更新本人游戏档案备注，传列表返回的 `akUid`、`source` 和新 `note`，空字符串清空。 |
| `/user/ak-accounts/profiles` | POST | 是 | 用户会话 | 发送 `{}` 自动分配首个空闲档案位（0 至 9），满额返回 `10003`。超时先核对列表。兼容指定 `subaccountUid` 创建或获取存档。 |
| `/user/ak-accounts/profiles` | DELETE | 是 | 用户会话 | 按 `akUid` 和 `source` 删除个人存档或解除森空岛绑定，同时撤销对应单档案 PAT。 |
| `/user/ak-accounts/operators` | GET | 是 | 用户会话 | 全量读取干员数据：`akUid` 和 `source` 可选，个人存档传列表返回的两项值；指定 `akUid` 时省略 `source` 会读取森空岛来源；两者均省略时读取默认来源。响应 Cache-Control 为 private, no-cache。 |
| `/user/ak-accounts/operators/save` | POST | 是 | 用户会话 | 按请求体 `source` 保存干员。`skland` 按 `playerInfo.akUid` 保存森空岛账号数据，其他值按 `subaccountInfo.subaccountUid` 写入本人已有存档。 |

### 终末地玩家数据（`/user/ef-accounts/**`）

| API 路径 | 方法 | 是否鉴权 | 鉴权方式 | 描述 |
|---|---|---|---|---|
| `/user/ef-accounts` | GET | 是 | 用户会话 | 按最近导入时间倒序列出本人绑定的终末地角色，含 `nickName`、`serverName`、`serverType`、`playerDataImported`、`source` 和本人备注 `note`，不含玩家数据正文。 |
| `/user/ef-accounts/profiles` | DELETE | 是 | 用户会话 | 必传 `roleId` 和 `serverId`，解除本人绑定、清除本人对应的已完成寻访任务并撤销匹配的游戏 PAT（含组合权限）。最后一名绑定用户删除时清除玩家快照和对应寻访明细。详见[删除游戏档案](user/终末地玩家数据接口文档.md#24-删除游戏档案)。 |
| `/user/ef-accounts/note/update` | POST | 是 | 用户会话 | 提交列表中的 `roleId`、`serverId` 和 `note`，更新本人绑定的备注，最多 255 字符。传空字符串清空，返回 `note: null`。未绑定返回 `80008`。详见[终末地玩家数据接口](user/终末地玩家数据接口文档.md#23-更新档案备注)。 |
| `/user/ef-accounts/player-data` | GET | 是 | 用户会话 | 不传参数默认读取已绑定角色中最新导入的玩家数据；也可传 `roleId`、可选 `serverId` 指定角色，须由当前用户导入过该角色的玩家数据；无可用默认数据返回 `10002`；响应 Cache-Control 为 private, no-cache。 |
| `/user/ef-accounts/player-data/save` | POST | 是 | 用户会话 | 请求体顶层必填 `roleId` 和 `serverId`。整份保存终末地玩家数据，已有则覆盖，首次上传同时建立角色绑定。 |

### 终末地寻访记录（`/user/ef-pool-records/**`）

| API 路径 | 方法 | 是否鉴权 | 鉴权方式 | 描述 |
|---|---|---|---|---|
| `/user/ef-pool-records/create-task` | POST | 是 | 用户会话 | 创建寻访记录导入任务并记录归属用户（匿名接口 `/ef/pool-record/create-task` 已下线）。 |
| `/user/ef-pool-records/check-task` | GET | 是 | 用户会话 | 查询任务状态，仅任务创建者可见，完成时返回 roleId / nickName。 |
| `/user/ef-pool-records/accounts` | GET | 是 | 用户会话 | 查询当前用户导入过寻访记录的终末地账户列表，按导入时间倒序。 |
| `/user/ef-pool-records/record` | GET | 是 | 用户会话 | 按 `roleId` 读取我的干员与武器寻访记录，须由当前用户导入过寻访记录；响应 Cache-Control 为 private, no-cache。 |

### 第三方应用授权管理（`/user/oauth/**`）

| API 路径 | 方法 | 是否鉴权 | 鉴权方式 | 描述 |
|---|---|---|---|---|
| `/user/oauth/grants` | GET | 是 | 用户会话 | 查看当前有效的第三方应用授权，包括仅签发访问令牌的授权。按应用分组返回权限、剩余时间和续期状态。 |
| `/user/oauth/grants/revoke` | POST | 是 | 用户会话 | 撤销我对某第三方应用的整体授权：删除该应用全部令牌并置台账为已吊销。 |
| `/user/oauth/grants/scopes` | GET | 是 | 用户会话 | 查看我对某应用的授权范围（已授予权限+可选权限），供前端渲染勾选状态。 |
| `/user/oauth/grants/scopes/grant` | POST | 是 | 用户会话 | 为已授权应用追加权限（只增不减），同步到已签发令牌，立即生效。 |
| `/user/oauth/grants/scopes/revoke` | POST | 是 | 用户会话 | 取消对某应用的已授权权限（只减不增，剩余不可为空），同步到已签发令牌。 |

### 个人访问令牌自助管理（`/user/pat/**`）

> PAT 是独立于会话与 OAuth access_token 的长期凭证，**全链路明文**：服务端保存令牌明文本身，列表接口可随时回看。以下接口本身用登录会话鉴权，PAT 不作为本组接口的凭证。

| API 路径 | 方法 | 是否鉴权 | 鉴权方式 | 描述 |
|---|---|---|---|---|
| `/user/pat` | POST | 是 | 用户会话 | 签发一枚 PAT。`name`、`expires_in`、`scope` 必填，有效期上限 10 年零 1 个月。`scope` 仅允许 `gama-data.read`、`gama-data.write` 或两者以英文逗号组合。未选或混入其他权限时返回 `90003`。`payload` 须指定本人已有的一个游戏档案，缺失或不匹配返回 `10002`。`client_id` 只能留空或填 `this_land_cloud`，传其他值返回 `10001`。响应返回令牌明文。历史令牌沿用原验证规则。同一档案允许多枚相同权限的令牌。 |
| `/user/pat/list` | GET | 是 | 用户会话 | 查看我的 PAT 列表（含已过期记录），按签发时间倒序；返回完整 `token` 明文、`tokenPrefix`、`scope`、有效期、`payload` 与剩余秒数。响应含凭证，须走 TLS 且不得写入访问日志/前端埋点。 |
| `/user/pat/reset` | POST | 是 | 用户会话 | 提交 `{"id":123}` 原子重置本人有效 PAT，保留应用、名称、权限、payload 和原签发时长，返回新 ID 和新令牌。含游戏读写之外权限的有效历史令牌返回 `90003`，原记录不变，仍可查看和撤销。原记录失效、档案不完整或不属于本人返回 `90019`。 |
| `/user/pat/revoke` | POST | 是 | 用户会话 | 按 `id` 撤销一条 PAT（物理删行），幂等；传他人 id 返回成功但不删任何行。 |
| `/user/pat/revoke-all` | POST | 是 | 用户会话 | 作废本人名下全部 PAT。改密、删除应用等账号侧安全事件**不联动** PAT，需用户自助调用。 |

> 重置请直接调用 `/user/pat/reset`。先签发再撤销会触发重复签发限制。详见 [PAT 接口文档](pat/PAT接口文档.md)。

> **payload 是固定结构实体 `PatPayload`**，DB 仍存 JSON 文本、读取时才反序列化成对象。**所有字段均可为空**（可传 `{}`、只填部分，或完全不传），未知键静默忽略、缺失字段为 `null`，序列化后 ≤ 4KB。当前字段：`game_uid`（string，消费端据此定位游戏账号；接受 `gameUid` 别名）、`game_name`（string，游戏名称，可空、不参与鉴权；接受 `gameName` 别名）与 `source`（string，可空。读取明日方舟干员时，精确等于 `skland` 代表森空岛账号，其他值或省略代表个人存档）。列表与签发响应只回传已定义字段，不再原样返回任意 KV；新增字段无需迁移存量数据。

### OAuth 客户端自助管理（`/user/oauth/client/**`）

| API 路径 | 方法 | 是否鉴权 | 鉴权方式 | 描述 |
|---|---|---|---|---|
| `/user/oauth/client/scopes` | GET | 是 | 用户会话 | 查询平台可自助配置的 OAuth 授权范围，供客户端注册/编辑页选择，不含元范围 all。 |
| `/user/oauth/client/register` | POST | 是 | 用户会话 | 注册 OAuth 客户端（默认待管理员审批），公共客户端无 secret，机密客户端明文 secret 仅返回一次。 |
| `/user/oauth/client/list` | GET | 是 | 用户会话 | 查询我的客户端列表（不返回 secret），按 owner_uid 隔离。 |
| `/user/oauth/client/{clientId}` | GET | 是 | 用户会话 | 查询客户端详情（不返回 secret），仅限自己名下的客户端。 |
| `/user/oauth/client/{clientId}/update` | POST | 是 | 用户会话 | 更新客户端信息，client_id/authMethod/grantTypes 不可修改。 |
| `/user/oauth/client/{clientId}/rotate-secret` | POST | 是 | 用户会话 | 轮换客户端密钥：新 secret 明文仅此一次返回，旧值立即失效。 |
| `/user/oauth/client/{clientId}/disable` | POST | 是 | 用户会话 | 停用客户端，停用后授权/换 token 均返回 90001 错误。 |
| `/user/oauth/client/{clientId}/enable` | POST | 是 | 用户会话 | 启用已停用的客户端。 |
| `/user/oauth/client/{clientId}/delete` | POST | 是 | 用户会话 | 删除客户端（不可恢复），级联吊销其名下全部令牌。 |

## 三、OAuth 协议端点（协议级认证，服务层校验）

| API 路径 | 方法 | 是否鉴权 | 鉴权方式 | 描述 |
|---|---|---|---|---|
| `/oauth2/authorize` | GET | 是 | 用户会话或 tcl_ticket | 授权码签发：第三方网站引导浏览器跳转至此，校验登录会话或跨站登录票据后 302 跳回回调地址，支持 PKCE。 |
| `/oauth2/authorize` | POST | 是 | 用户会话或 tcl_ticket | 授权码签发 POST 变体：跨站登录页可用表单 POST 携带 tcl_ticket，避免票据出现在 URL/日志中，参数与 GET 一致。 |
| `/oauth2/ticket` | POST | 是 | 用户会话 | 登录页提交 JSON，必填 `response_type=code`、`client_id`、`redirect_uri`，按原请求传入 `scope`、`state`、`code_challenge`、`code_challenge_method`。校验已登记回调和 PKCE 后签发短时票据，仅供同一组参数的 `/oauth2/authorize` 使用一次。 |
| `/oauth2/consent/info` | GET | 是 | 用户会话 | 分别返回本次申请 `requestedScopes`、初始勾选 `scopes`、已保存偏好 `grantedScopes`、平台可选权限 `selectableScopes` 以及客户端信息和回调地址。旧确认单的本次申请可能未知。 |
| `/oauth2/consent` | POST | 是 | 用户会话 | 同意时按最终勾选签发授权码。省略 `scopes` 时沿用初始勾选。改选会保存偏好并同步该用户在同一应用的已有授权。拒绝后回跳 `error=access_denied`。权限校验失败可改选重试，初始范围已变或确认单失效返回 `90011`。 |
| `/oauth2/token` | POST | 是 | client_id+client_secret / 授权码 / refresh_token / PKCE | OAuth 令牌交换与刷新：支持 authorization_code 和 refresh_token 两种 grant_type，机密客户端需校验 secret。 |
| `/oauth2/revoke` | POST | 是 | client_id+client_secret | 吊销令牌（RFC 7009）：自动识别 access_token/refresh_token 并立即失效，幂等，不泄露令牌是否有效。 |
| `/oauth2/account/send-delete-code` | POST | 是 | 请求体 refresh_token | 给凭证所属用户的绑定邮箱发送注销专用验证码，不需要 access_token。 |
| `/oauth2/account/delete` | POST | 是 | 请求体 refresh_token + 邮箱验证码 | code 为 6 位数字；校验后保存注销审计，删除用户主记录、游戏绑定并清理登录会话，其余业务数据保留。详见 [账户注销接口文档](user/账户注销接口文档.md)。 |

## 四、OAuth access_token 鉴权接口（`Authorization: Bearer {access_token}`）

### 用户信息

| API 路径 | 方法 | 是否鉴权 | 鉴权方式 | 描述 |
|---|---|---|---|---|
| `/oauth2/userinfo` | GET | 是 | OAuth access_token + `user.read` scope | 获取授权用户信息（uid、用户名、昵称、头像），供无自有账户体系的接入方直接以 TCL 用户登录。 |

### 用户配置（`/oauth2/config/**`，client_id 取自 OAuth token）

| API 路径 | 方法 | 是否鉴权 | 鉴权方式 | 描述 |
|---|---|---|---|---|
| `/oauth2/config/save` | POST | 是 | OAuth access_token + `config.write` | 新建或覆盖当前用户、当前客户端的配置。 |
| `/oauth2/config/save-if-match` | POST | 是 | OAuth access_token + `config.write` | 条件更新配置，hash 不匹配返回 409 与最新 hash。 |
| `/oauth2/config/quota` | GET | 是 | OAuth access_token + `config.read` | 查询当前用户的全局配置配额和占用字节数。 |
| `/oauth2/config/list` | GET | 是 | OAuth access_token + `config.read` | 按分类查询令牌对应客户端名下的用户配置，可按版本、名称过滤。 |
| `/oauth2/config/delete` | POST | 是 | OAuth access_token + `config.write` | 按 id 删除当前用户、当前客户端的配置。 |

缺少相应权限返回业务码 `80008`。配置接口不接受 PAT。撤销应用授权使对应 OAuth 令牌失效，已保存的配置仍保留。

### 排班表（`/oauth2/schedule/**`）

| API 路径 | 方法 | 是否鉴权 | 鉴权方式 | 描述 |
|---|---|---|---|---|
| `/oauth2/schedule/list` | GET | 是 | OAuth access_token + `config.read` scope | 查询当前令牌用户自己的排班表列表，按更新时间倒序，用户取自 access_token。 |
| `/oauth2/schedule/save` | POST | 是 | OAuth access_token + `config.write` scope | 保存排班表（创建/覆盖更新），用户取自 access_token，请求参数不可指定。 |
| `/oauth2/schedule/delete` | POST | 是 | OAuth access_token + `config.write` scope | 删除自己的排班表，归属按 access_token 中的用户校验。 |

### 游戏账号与干员数据（`/oauth2/ak-accounts/**`）

| API 路径 | 方法 | 是否鉴权 | 鉴权方式 | 描述 |
|---|---|---|---|---|
| `/oauth2/ak-accounts` | GET | 是 | OAuth access_token + `gama-data.read` scope | 查询当前 OAuth 用户可用的数据来源列表（森空岛账号和个人存档，含来源标识）。 |
| `/oauth2/ak-accounts/note/update` | POST | 是 | OAuth access_token + `gama-data.write` scope | 传 `akUid`、`source` 和 `note` 更新本人的森空岛账号或个人存档备注，空字符串清空。详见[更新档案备注](oauth/OAuth游戏数据接口文档.md#25-更新档案备注)。 |
| `/oauth2/ak-accounts/profiles` | POST | 是 | OAuth access_token + `gama-data.write` scope | 发送 `{}` 自动分配个人档案位，也可指定本人的 `subaccountUid` 创建或获取存档。 |
| `/oauth2/ak-accounts/operators` | GET | 是 | OAuth access_token + `gama-data.read` scope | 全量读取干员数据。`akUid` 和 `source` 均为必填查询参数，两者均取自账号列表。缺失、空白或存档来源不一致返回业务码 `10002`。响应仅允许私人缓存且每次回源校验。 |
| `/oauth2/ak-accounts/operators/save` | POST | 是 | OAuth access_token + `gama-data.write` scope | 按请求体 `source` 保存干员。`skland` 按 `playerInfo.akUid` 保存森空岛账号数据，其他值按 `subaccountInfo.subaccountUid` 写入本人已有存档。 |

### 终末地玩家数据（`/oauth2/ef-accounts/**`）

| API 路径 | 方法 | 是否鉴权 | 鉴权方式 | 描述 |
|---|---|---|---|---|
| `/oauth2/ef-accounts` | GET | 是 | OAuth access_token + `gama-data.read` scope | 查询当前令牌用户已绑定的终末地角色列表（不含玩家数据正文），按最近导入时间倒序。 |
| `/oauth2/ef-accounts/note/update` | POST | 是 | OAuth access_token + `gama-data.write` scope | 传 `roleId`、`serverId` 和 `note` 更新本人已绑定角色在指定服的备注，空字符串清空。详见[更新档案备注](oauth/OAuth终末地数据接口文档.md#24-更新档案备注)。 |
| `/oauth2/ef-accounts/player-data` | GET | 是 | OAuth access_token + `gama-data.read` scope | 不传参数默认读取已绑定角色中最新导入的玩家数据；也可传 `roleId`、可选 `serverId` 指定角色，须由令牌用户导入过该角色的玩家数据；无可用默认数据返回 `10002`；响应 Cache-Control 为 private, no-cache。 |
| `/oauth2/ef-accounts/player-data/save` | POST | 是 | OAuth access_token + `gama-data.write` scope | 请求体顶层必填 `roleId` 和 `serverId`。整份保存终末地玩家数据，已有则覆盖，首次上传同时建立角色绑定。 |

### 终末地寻访记录（`/oauth2/ef-pool-records/**`）

| API 路径 | 方法 | 是否鉴权 | 鉴权方式 | 描述 |
|---|---|---|---|---|
| `/oauth2/ef-pool-records/create-task` | POST | 是 | OAuth access_token + `gama-data.write` scope | 创建寻访记录导入任务，任务归属取令牌用户 uid，返回 taskId 供轮询。 |
| `/oauth2/ef-pool-records/check-task` | GET | 是 | OAuth access_token + `gama-data.read` scope | 查询任务状态，仅任务创建者可见，完成时返回 roleId / nickName。 |
| `/oauth2/ef-pool-records/accounts` | GET | 是 | OAuth access_token + `gama-data.read` scope | 查询当前令牌用户导入过寻访记录的终末地账户列表，按导入时间倒序。 |
| `/oauth2/ef-pool-records/record` | GET | 是 | OAuth access_token + `gama-data.read` scope | 按 `roleId` 读取干员与武器寻访记录，须由令牌用户导入过寻访记录；响应 Cache-Control 为 private, no-cache。 |

### 个人访问令牌（应用视角，仅限已开通直连认证的客户端）

| API 路径 | 方法 | 是否鉴权 | 鉴权方式 | 描述 |
|---|---|---|---|---|
| `/oauth2/pat` | POST | 是（refresh_token） | 请求体 `refresh_token` 校验 + 直连认证开关（direct_auth_enabled=1） | 直连应用为当前用户签发 PAT。`name`、`expires_in`、`scope` 必填，须提供本人已有游戏档案的 `payload`，缺失或不匹配返回 `10002`。`scope` 与 `/user/pat` 一致，仅允许 `gama-data.read`、`gama-data.write` 或两者组合。`client_id` 取凭证所属应用。refresh_token 不消费、不轮转。凭证无效 `90009`，未开通直连 `90014`，缺失、空白或包含不可选的权限时返回 `90003`。同一档案允许多枚相同权限的令牌。 |
| `/oauth2/pat/list` | GET | 是 | OAuth access_token + 直连认证开关（direct_auth_enabled=1） | 查询当前用户的全部 PAT（含完整令牌明文及已过期记录），按 uid 隔离，包含用户自助及其它应用签发的令牌；clientId 仅用于准入校验，未开通直连认证返回 `90014`。 |
| `/oauth2/pat/revoke` | POST | 是 | OAuth access_token + 直连认证开关（direct_auth_enabled=1） | 按 `id` 撤销当前用户的一条 PAT（与 user 侧一致），也支持按 `token` 明文撤销；两者必须且只能提供一个。按 uid + id/token 精确匹配，跨应用、幂等，不能撤销其它用户的令牌。 |
| `/oauth2/pat/revoke-all` | POST | 是 | OAuth access_token + 直连认证开关（direct_auth_enabled=1） | 与 user 侧一致，撤销当前用户跨应用的全部 PAT，仅按 access_token 的 uid 删除，幂等。 |

## 五、旧系统直连登录对接端点

| API 路径 | 方法 | 是否鉴权 | 鉴权方式 | 描述 |
|---|---|---|---|---|
| `/oauth2/direct-session` | POST | 是 | client_id + client_secret | 直连登录-发起会话：旧系统后端以密钥换取短时会话凭证（channel），前端持凭证调直连接口，secret 不暴露给浏览器。 |
| `/oauth2/direct-login` | POST | 是 | channel 短时凭证 + 账号密码/邮箱验证码 | 直连登录-提交凭证：前端直接向 TCL 提交登录凭证（不经旧系统后端），校验通过返回一次性登录票据。 |
| `/oauth2/direct-register` | POST | 是 | channel 短时凭证 + 注册信息（邮箱验证码） | 直连注册：注册信息由浏览器直接提交 TCL 创建用户，返回一次性登录票据供旧系统后端兑换用户信息。 |
| `/oauth2/direct-user` | POST | 是 | client_id + client_secret + 一次性票据 | 直连登录-兑换用户信息：凭一次性票据兑换用户信息并签发 OAuth 令牌，校验票据归属与未消费，需开通直连认证。 |

## 六、内部迁移端点（不对外，仅内网访问）

| API 路径 | 方法 | 是否鉴权 | 鉴权方式 | 描述 |
|---|---|---|---|---|
| `/oauth2/internal/migrate-token` | POST | 是 | Ed25519 验签 + 时间窗 + nonce 防重放（ts/nonce/kid/sig） | 迁移兑换：BackEndV3 服务端凭旧自签 token 对应的 uid 换取一对全新 TCL 令牌（access+refresh）。 |

## 七、PAT 鉴权接口（`Authorization: Bearer {PAT}` 或 `TCL-Token`）

> 本组是 PAT 的**消费面**：PAT 在此作为请求凭证，由 `PatAuthInterceptor` 独立校验，不经过 `OAuthAuthInterceptor`。凭证无效、格式不符或已过期统一返回 `80001`；scope 不足或账号不归属返回 `80008`；payload 非法返回 `10002`。

游戏 PAT 指定了档案时只允许读取该档案。未指定时，按读取权限选取当前游戏下本人的最新档案。列表最多一条。无可用档案时动态列表为空，详情返回 `10002`。显式参数不匹配、定位信息残缺、指定档案失效或未指定档案却尝试写入时返回 `90020`。

明日方舟账号列表和终末地角色列表也可以使用 `/pat` 路径和 PAT 凭证。详见 [PAT 接口文档第 7.7 节](pat/PAT接口文档.md#77-账号和角色列表)。

| API 路径 | 方法 | 是否鉴权 | 鉴权方式 | 描述 |
|---|---|---|---|---|
| `/pat/ak-accounts/operators` | GET | 是 | PAT + `gama-data.read` scope（或 `all`） | 指定档案或当前游戏最新档案。两个查询参数须同时匹配或一起省略。只读取 PAT 所属用户已绑定的账号或存档。响应 `Cache-Control: private, no-cache`，结构与 OAuth2 版一致。 |
| `/pat/ak-accounts/operators/save` | POST | 是 | PAT + `gama-data.write` scope（或 `all`） | 按请求体 `source` 保存干员。`skland` 使用 `playerInfo.akUid`，其他值使用 PAT 用户本人的 `subaccountInfo.subaccountUid`。请求和响应与 OAuth 上传接口一致。 |
| `/pat/ef-accounts/player-data` | GET | 是 | PAT + `gama-data.read` scope（或 `all`） | `roleId` 和 `serverId` 须与本次目标一致或同时省略。未指定档案时按玩家数据保存时间选取。未导入该角色玩家数据返回 `80008`，不回退。响应与 `/oauth2/ef-accounts/player-data` 一致，含 `Cache-Control: private, no-cache`。 |
| `/pat/ef-accounts/player-data/save` | POST | 是 | PAT + `gama-data.write` scope（或 `all`） | 上传终末地玩家数据，请求及响应与 OAuth 上传接口一致。请求体顶层必填 `roleId` 和 `serverId`，令牌必须完整指定档案并匹配原绑定。新旧 PAT 均支持，复用同一保存服务、事务与按角色限流。 |

> 已迁入 `tlc_pat` 的旧令牌继续走本组接口。一次性 PAT 迁移端点已下线，应用不再提供旧令牌搬迁入口。
