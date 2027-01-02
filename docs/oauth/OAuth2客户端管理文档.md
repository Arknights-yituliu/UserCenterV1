# OAuth2 客户端管理接口文档

> 名称兼容：示例统一使用 `TCL-Token`、`TCL-Client-Id`、`tcl_ticket`；对应入口仍接受旧名称 `UC-Token`、`UC-Client-Id`、`uc_ticket`。同一项新旧名称同时提供且非空值不一致时返回 `10001`；令牌解析仍优先使用 `Authorization: Bearer`。此说明不新增端点的认证要求，也不改变归档接口的历史状态。

## 1. 文档说明

本文档描述 UserCenter OAuth2 客户端自助管理接口，供客户端管理页面和第三方开发者后台接入使用。

- 接口前缀：`/user/oauth/client`
- 请求格式：注册和更新接口使用 `application/json`；其他接口无请求体
- 响应格式：统一为 `{code,msg,data}`
- 身份认证：使用 UserCenter 登录会话，不使用 OAuth access token
- 权限边界：当前用户只能查询和操作自己名下的客户端

所有管理接口都必须携带以下任一请求头：

```http
Authorization: Bearer <TCL_SESSION_TOKEN>
```

或：

```http
TCL-Token: <TCL_SESSION_TOKEN>
```

推荐统一使用 `Authorization: Bearer`。

## 2. 统一响应

成功响应：

```json
{
  "code": 200,
  "msg": "操作成功",
  "data": null
}
```

失败响应：

```json
{
  "code": 10002,
  "msg": "客户端名称不能为空",
  "data": null
}
```

调用方必须以响应体中的 `code` 判断业务是否成功，不能只判断 HTTP 状态码。

## 3. 客户端类型

### 3.1 公共客户端

适用于无后端 Web 应用、桌面应用等不能安全保存密钥的程序。

```json
{
  "authMethod": "none"
}
```

行为：

- 不生成、不保存、不返回 `client_secret`。
- 注册响应中的 `clientSecret` 明确为 `null`。
- 使用 Authorization Code + PKCE S256。
- 换码、刷新和吊销时只提交 `client_id`，不能依赖客户端密钥。
- 不支持密钥轮换。

### 3.2 加密客户端

适用于后端服务或 BFF 等能够安全保存密钥的程序。

```json
{
  "authMethod": "client_secret_post"
}
```

行为：

- 注册时生成 `client_secret`，明文仅在注册响应中返回一次。
- 服务端只保存 BCrypt 哈希，之后无法查询原始密钥。
- 换码、刷新和吊销时通过表单参数提交 `client_id` 和 `client_secret`。
- 可通过密钥轮换接口生成新密钥，旧密钥立即失效。

当前不支持 `client_secret_basic`。

## 4. 字段约束

### 4.1 注册字段

| 字段 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `clientName` | string | 是 | 客户端名称，最长 128 个字符 |
| `redirectUris` | string[] | 是 | 回调地址白名单，1 至 10 个 |
| `scopes` | string[] | 是 | 允许申请的权限范围，不能为空 |
| `grantTypes` | string[] | 是 | 授权类型，必须包含 `authorization_code` |
| `authMethod` | string | 是 | `none` 或 `client_secret_post` |
| `websiteOrigin` | string | 否 | 无后端 Web 应用或网站的 Origin，最长 255 个字符 |
| `accessTokenTtl` | number | 否 | access token 有效期，单位秒，最小 60 |
| `refreshTokenTtl` | number | 否 | refresh token 有效期，单位秒，最小 300 |
| `rotateRefreshToken` | boolean | 否 | 是否开启 refresh token 轮转，默认 `false`（固定凭证） |

`grantTypes` 只允许以下值：

- `authorization_code`
- `refresh_token`

未登记 `refresh_token` 时，授权码兑换成功后不会签发 refresh token，也不能调用刷新流程。

#### `rotateRefreshToken` 说明

- `false`（默认）：refresh token 为固定凭证，刷新只返回新的 access token，客户端无需替换本地 refresh token。
- `true`：刷新会换发新的 refresh token，响应中额外返回 `refresh_token`，客户端**必须替换本地保存的旧值**；旧值在 60 秒宽限期后再次使用会被判定为泄露，服务端将作废该次授权派生的全部令牌。
- 开启前必须确认接入方具备"响应含 `refresh_token` 时持久化替换"的能力；由业务后端代持 refresh token 时，需保证写入成功再响应业务请求。
- 该开关可在更新客户端接口中随时调整（`OAuthClientUpdateRequest.rotateRefreshToken`，不传表示不修改）。

`scopes` 只能从平台支持的范围中选择。客户端管理页应先调用下方的 scope 元数据接口获取可选项，不能自行拼接新的 scope 标识。

### 4.2 可配置授权范围

```http
GET /user/oauth/client/scopes
Authorization: Bearer <TCL_SESSION_TOKEN>
```

响应中的每一项包含 `code`、`name`、`description` 和 `sensitive`。其中 `sensitive=true` 表示该范围可读取或操作敏感用户数据，前端应在客户端配置与用户授权确认时突出展示。

当前支持：

| scope | 用途 |
| --- | --- |
| `user.read` | 读取用户 ID、昵称和头像；调用 `/oauth2/userinfo` 必需 |
| `user.profile` | 预留给个人资料读写能力 |
| `config.read` | 读取当前客户端名下的用户配置与配置配额 |
| `config.write` | 创建、修改或删除当前客户端名下的用户配置 |
| `gama-data.read` | 读取用户游戏数据（覆盖全部游戏） |
| `gama-data.write` | 写入用户游戏数据（覆盖全部游戏） |

客户端登记的 scopes 是其可申请范围上限；授权请求未携带 `scope` 时，服务端会签发该客户端登记的全部范围。

游戏权限覆盖全部游戏，读写分开。新请求使用 `gama-data.read` 或 `gama-data.write`，提交已下线的单游戏标识返回 `90003`。

#### 4.2.1 元范围 `all`（仅限管理员手工授予）

`all` 是通配范围：令牌 scope 为 `all` 时，所有 `UserContext.requireScope` 校验一律放行。它有以下约束：

- **不可自助配置**：上述 scope 元数据接口不返回它，注册 / 更新接口提交即报参数错误（`10001`），只能由管理员直接写 `oauth_client.scopes`。
- **仅限机密客户端**：`auth_methods=client_secret_post` 才生效；公共客户端即使被手工写库，签发令牌时也会被拒绝（`90003`），避免 `redirect_uri` 被劫持后拿到全权限。
- **可申请任意子集**：登记 `all` 的客户端申请任意具体 scope 子集都合法；请求未携带 `scope` 时签发通配令牌（`scope=all`）。该逻辑在 `OAuthTokenServiceImpl.normalizeScope` 统一把关，授权码、直连登录、迁移兑换三条签发路径都生效。

**注意**：`all` 会绕过所有 scope 校验，等同全部接口权限，泄密后果等同于客户端凭据泄漏，请只授予受信的第一方服务端应用，并在撤销授权时按普通令牌一并吊销。

### 4.3 地址规则

`redirectUris` 规则：

- 必须是绝对 URI。
- 生产环境必须使用 HTTPS。
- 本地开发允许 HTTP，但主机只能是 `localhost`、`127.0.0.1` 或 `::1`。
- 禁止 user-info 和 fragment。
- 授权时按完整字符串精确匹配，包括协议、主机、端口、路径和查询参数。
- 单项不能包含英文逗号，不能带首尾空格。

有效示例：

```text
https://spa.example.com/oauth/callback
http://localhost:5173/oauth/callback
http://127.0.0.1:5173/oauth/callback
http://[::1]:5173/oauth/callback
```

无效示例：

```text
http://spa.example.com/oauth/callback
http://localhost.example.com/oauth/callback
https://user@spa.example.com/oauth/callback
https://spa.example.com/oauth/callback#fragment
```

`websiteOrigin` 只能包含协议、主机和可选端口，例如：

```text
https://spa.example.com
http://localhost:5173
```

不能包含路径、查询参数、fragment、user-info 或末尾 `/`。

注意：登记 `websiteOrigin` 后，服务端会将其同步到独立审核表 `oauth_client_origin`，默认处于待管理员审批状态，即列表/详情中的 `originApproved=false`。只有管理员审批通过（`originApproved=true`）后该 Origin 才会进入服务端运行时 CORS 白名单；更新客户端时若修改了 `websiteOrigin`，该 Origin 会重新回到待审批状态。

## 5. 注册客户端

```http
POST /user/oauth/client/register
Authorization: Bearer <TCL_SESSION_TOKEN>
Content-Type: application/json
```

### 5.1 注册无后端 Web 应用的公共客户端

请求：

```json
{
  "clientName": "Example Web App",
  "redirectUris": [
    "https://spa.example.com/oauth/callback",
    "http://localhost:5173/oauth/callback"
  ],
  "scopes": ["user.read"],
  "grantTypes": ["authorization_code", "refresh_token"],
  "authMethod": "none",
  "websiteOrigin": "https://spa.example.com",
  "accessTokenTtl": 7200,
  "refreshTokenTtl": 7776000
}
```

响应：

```json
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "clientId": "cl_0123456789abcdef01234567",
    "clientSecret": null,
    "authMethod": "none",
    "clientName": "Example Web App",
    "ownerEnabled": true,
    "adminApproved": false,
    "directAuthEnabled": false
  }
}
```

### 5.2 注册加密客户端

请求：

```json
{
  "clientName": "Example Backend",
  "redirectUris": ["https://backend.example.com/oauth/callback"],
  "scopes": ["user.read"],
  "grantTypes": ["authorization_code", "refresh_token"],
  "authMethod": "client_secret_post",
  "websiteOrigin": "https://backend.example.com"
}
```

响应：

```json
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "clientId": "cl_0123456789abcdef01234567",
    "clientSecret": "sk_0123456789abcdef0123456789abcdef",
    "authMethod": "client_secret_post",
    "clientName": "Example Backend",
    "ownerEnabled": true,
    "adminApproved": false,
    "directAuthEnabled": false
  }
}
```

`clientSecret` 只显示一次。客户端管理页面应在成功后明确提示开发者立即保存，离开页面后不能再次查看。

注册成功后系统固定启用以下安全策略：

- `requirePkce=true`
- `requireAuthConsent=true`
- `ownerEnabled=true`
- `adminApproved=false`
- `directAuthEnabled=false`

新客户端创建后默认处于待管理员审批状态，不能发起授权、兑换授权码、刷新令牌或使用旧系统直连认证。管理员审批通过后 `adminApproved` 变为 `true`，客户端才可使用 OAuth2；直连登录和直连注册还需要管理员单独把 `directAuthEnabled` 开启。客户端自助管理接口不能修改这两个管理员字段。

客户端实际可用条件为：

```text
ownerEnabled && adminApproved
```

直连登录和直连注册的可用条件为：

```text
ownerEnabled && adminApproved && directAuthEnabled
```

单个开发者账号可创建的客户端数量受服务端配置限制，超过上限返回 `90012`。

## 6. 查询客户端列表

```http
GET /user/oauth/client/list
Authorization: Bearer <TCL_SESSION_TOKEN>
```

响应：

```json
{
  "code": 200,
  "msg": "操作成功",
  "data": [
    {
      "clientId": "cl_0123456789abcdef01234567",
      "clientName": "Example Web App",
      "authMethod": "none",
      "grantTypes": ["authorization_code", "refresh_token"],
      "redirectUris": ["https://spa.example.com/oauth/callback"],
      "scopes": ["user.read"],
      "requirePkce": true,
      "requireAuthConsent": true,
      "accessTokenTtl": 7200,
      "refreshTokenTtl": null,
      "defaultAccessTokenTtl": 7200,
      "defaultRefreshTokenTtl": 7776000,
      "websiteOrigin": "https://spa.example.com",
      "originApproved": false,
      "ownerEnabled": true,
      "adminApproved": false,
      "directAuthEnabled": false,
      "createTime": "2026-09-04T12:00:00"
    }
  ]
}
```

列表按创建时间倒序返回，不包含 `clientSecret`。

列表和详情均返回两种令牌的自定义有效期和当前服务端默认值，单位为秒。`accessTokenTtl` 和 `refreshTokenTtl` 为 `null` 时使用对应的默认值。显式设置与默认值相等的秒数仍属于自定义设置。旧版接口缺少字段时，调用方应提示当前配置未知，暂不提供恢复默认操作。

## 7. 查询客户端详情

```http
GET /user/oauth/client/{clientId}
Authorization: Bearer <TCL_SESSION_TOKEN>
```

示例：

```http
GET /user/oauth/client/cl_0123456789abcdef01234567
```

`data` 字段结构与列表中的单个对象相同，不包含 `clientSecret`。

查询不属于当前用户的客户端时返回 `80008`；客户端不存在时返回 `90001`。

## 8. 更新客户端

```http
POST /user/oauth/client/{clientId}/update
Authorization: Bearer <TCL_SESSION_TOKEN>
Content-Type: application/json
```

请求：

```json
{
  "clientName": "Example Web App Production",
  "redirectUris": [
    "https://spa.example.com/oauth/callback",
    "http://localhost:5173/oauth/callback"
  ],
  "scopes": ["user.read"],
  "websiteOrigin": "https://spa.example.com",
  "accessTokenTtl": 7200,
  "refreshTokenTtl": 7776000
}
```

成功响应：

```json
{
  "code": 200,
  "msg": "操作成功",
  "data": null
}
```

创建后不能修改：

- `clientId`
- `authMethod`
- `grantTypes`
- `requirePkce`
- `requireAuthConsent`
- `adminApproved`
- `directAuthEnabled`

更新接口采用完整覆盖语义，`clientName`、`redirectUris` 和 `scopes` 必须全部提交，不能只提交单个变更字段。

两个有效期独立更新。旧调用方省略时长或传入 `null` 均保持原值，只有明确传入恢复标志才清空自定义配置。

| 操作 | Access Token | Refresh Token |
| --- | --- | --- |
| 保持不变 | 省略该项 | 省略该项 |
| 恢复默认 | `"resetAccessTokenTtl": true` | `"resetRefreshTokenTtl": true` |
| 自定义秒数 | `"accessTokenTtl": 120`，至少 60 秒 | `"refreshTokenTtl": 900`，至少 300 秒 |

同一种令牌不能同时传入非空时长和为 `true` 的恢复标志，冲突返回 `10002`，本次更新不落库。保存设置不会改变已签发令牌的到期时间。新签发时按客户端配置或当时的服务端默认值计算。直连登录也会签发 Refresh Token，即使未登记 `refresh_token` 授权类型。

## 9. 轮换客户端密钥

仅适用于 `authMethod=client_secret_post` 的加密客户端。

```http
POST /user/oauth/client/{clientId}/rotate-secret
Authorization: Bearer <TCL_SESSION_TOKEN>
```

响应：

```json
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "clientId": "cl_0123456789abcdef01234567",
    "clientSecret": "sk_new_secret_value",
    "authMethod": "client_secret_post",
    "clientName": "Example Backend",
    "ownerEnabled": true,
    "adminApproved": true,
    "directAuthEnabled": true
  }
}
```

轮换成功后旧密钥立即失效，新密钥明文仅返回一次。公共客户端调用此接口返回：

```json
{
  "code": 10003,
  "msg": "公共客户端没有可轮换的密钥",
  "data": null
}
```

## 10. 停用客户端

```http
POST /user/oauth/client/{clientId}/disable
Authorization: Bearer <TCL_SESSION_TOKEN>
```

停用后，新的授权、授权码兑换和 refresh token 刷新将被拒绝。成功响应的 `data` 为 `null`。

停用操作不会删除客户端，可稍后重新启用。

## 11. 启用客户端

```http
POST /user/oauth/client/{clientId}/enable
Authorization: Bearer <TCL_SESSION_TOKEN>
```

成功响应的 `data` 为 `null`。如果客户端仍在等待管理员审批或已被管理员封禁，用户不能自行启用，返回 `90013`。管理员审批只会令 `adminApproved` 变为 `true`；如果所有者曾主动停用客户端，审批后仍需所有者调用本接口启用。

## 12. 删除客户端

```http
POST /user/oauth/client/{clientId}/delete
Authorization: Bearer <TCL_SESSION_TOKEN>
```

删除行为：

- 级联吊销该客户端名下全部 access token 和 refresh token。
- 物理删除客户端记录。
- 操作不可恢复。

客户端管理页面应在删除前进行明确的二次确认，并展示客户端名称和 `clientId`，避免误删。

## 13. 管理员审批

当前仓库没有管理员身份和权限管理模块，因此客户端自助接口不提供审批或直连认证开通操作。两项操作必须由可信管理后台或受控数据库运维流程执行，不能把修改 `adminApproved`、`directAuthEnabled` 的能力开放给普通用户。

管理 API 和数据库都使用正向语义。API 字段为 `ownerEnabled`、`adminApproved`、`directAuthEnabled`，对应数据库列为 `owner_enabled`、`admin_approved`、`direct_auth_enabled`。

管理员核对客户端名称、所有者、回调地址、Origin、权限范围和用途后，通过受控的数据库运维将对应客户端的 `adminApproved` 置为 `true` 完成审批；拒绝审批时保持 `adminApproved=false`。

审批通过后，如果 `ownerEnabled=true`，客户端立即可用；如果所有者已经主动停用，仍需所有者重新启用。

管理员为已审批的加密客户端开通直连登录和直连注册时，将对应客户端的 `directAuthEnabled` 置为 `true`；关闭时改回 `false`。服务端会在发起会话、提交登录或注册信息、兑换 ticket 时重新校验，所以关闭后尚未使用的 channel 和 ticket 也不能继续完成认证。管理员审批不会自动开通直连认证。

## 14. 常见错误码

| code | 含义 | 常见场景 |
| --- | --- | --- |
| `200` | 操作成功 | 请求已完成 |
| `10001` | 参数错误 | 未知 `authMethod`、未知 grant type、非法 URI |
| `10002` | 参数校验失败 | 必填字段为空、长度或 TTL 不符合要求 |
| `10003` | 非法操作 | 公共客户端尝试轮换密钥 |
| `40001` | 系统繁忙 | 未处理的服务端异常 |
| `80001` | 未登录或登录已失效 | 缺少或使用无效 TCL 会话 token |
| `80008` | 无权限操作 | 操作了其他用户的客户端 |
| `90001` | 客户端不存在或已停用 | clientId 不存在，或 OAuth 流程使用了停用客户端 |
| `90012` | 客户端数量已达上限 | 当前账号无法继续注册客户端 |
| `90013` | 客户端待管理员审批或已被封禁 | 未审批客户端发起 OAuth 请求，或尝试自行解除管理员控制 |
| `90014` | 客户端未开通直连认证能力 | 未列入可信白名单的客户端调用直连登录或直连注册 |

错误消息可能包含更具体的参数说明，前端可展示 `msg`，但业务分支应以 `code` 为准。

## 15. 客户端管理页面建议

客户端列表建议至少展示：

- 客户端名称和 `clientId`
- 客户端类型：公共客户端或加密客户端
- 状态：待审批、启用、停用或管理员封禁
- 直连认证能力：已开通或未开通（只读）
- 回调地址和网站 Origin
- 授权类型与 scopes
- 创建时间

操作规则：

- 公共客户端隐藏“轮换密钥”操作。
- 加密客户端注册或轮换后，仅在结果页显示一次密钥并提示立即保存。
- 待审批或管理员封禁时禁用“启用”操作，并展示管理员审批提示。
- 删除操作必须二次确认。
- 保存回调地址时保持原始完整字符串，不能擅自移除端口、路径或查询参数。
- `websiteOrigin` 修改后 Origin 会自动回到待审批状态（`originApproved=false`），需要管理员重新审批通过后才重新进入 CORS 白名单。

## 16. 无后端 Web 应用创建后的接入要求

注册公共客户端后，无后端 Web 应用还需要满足以下条件才能完成 OAuth2 登录：

1. 每次发起授权前生成随机 `state` 和 PKCE `code_verifier`。
2. 使用 SHA-256 计算 `code_challenge`，并提交 `code_challenge_method=S256`。
3. 回调后先校验 `state`，再使用 `client_id`、授权码、精确的 `redirect_uri` 和 `code_verifier` 换取令牌。
4. 浏览器请求中不得包含或持久化 `client_secret`。
5. 客户端登记的 `websiteOrigin` 必须已通过管理员审批（列表/详情中的 `originApproved=true`），该 Origin 才会进入服务端运行时 CORS 白名单，浏览器跨域请求才能放行。

OAuth2 授权、换码、刷新、吊销和 userinfo 接口不属于本文档范围，参见《无后端 Web 应用 OAuth2 接入文档》。
