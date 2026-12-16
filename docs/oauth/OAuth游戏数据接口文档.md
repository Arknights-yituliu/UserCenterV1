# OAuth 游戏数据接口

本文档面向 OAuth 接入方，说明通过 OAuth access_token 访问游戏账号和干员数据的接口。接口复用用户侧既有服务逻辑；用户身份与 OAuth 客户端均由 access_token 决定，请求参数不能指定或覆盖它们。

## 1. 通用约定

### 1.1 认证

所有接口都需要携带有效的 OAuth access_token：

```http
Authorization: Bearer <access_token>
```

服务端从令牌解析出用户 `uid`、OAuth 客户端 `client_id` 与已授权的 `scope` 并注入请求上下文，接入方不能通过请求参数指定这两个值。

令牌缺失、无效或已过期时响应 `code=80001`。

### 1.2 授权范围

| scope | 可访问接口 |
| --- | --- |
| `arknights-data.read` | 读取已绑定游戏账号、干员数据和仓库物品存量 |
| `arknights-data.write` | 保存游戏账号角色信息、干员数据与个人存档干员数据，更新档案备注，设置默认来源，解除绑定 |
| `gama-data.read` | 上级范围：覆盖全部游戏的读取能力，等价于持有一切 `*-data.read` |
| `gama-data.write` | 上级范围：覆盖全部游戏的写入能力，等价于持有一切 `*-data.write` |

缺少所需 scope 时响应 `code=80008`，`msg` 形如 `缺少授权范围: arknights-data.read`。客户端必须在注册时登记相应 scope，并在授权请求中申请它。

> 范围存在上下级关系：登记并申请 `gama-data.read` 的客户端可访问本组全部读接口（兼容存量客户端）；只登记 `arknights-data.read` 的客户端**不能**访问终末地接口，反之亦然。写范围不隐含读范围。

OAuth Token 仍同时绑定用户与客户端，用于客户端认证和 scope 校验；游戏账号绑定关系只按 Token 中的用户 `uid` 校验，不按 `client_id` 拆分。

### 1.3 令牌来源

本文档的接口只要求一个有效 access_token，来源不限：

| 场景 | 获取方式 |
| --- | --- |
| 后端服务 / BFF（能安全保存 client_secret） | 授权码 + PKCE，由业务后端换码，见《加密客户端 OAuth2 接入文档》 |
| 无后端 Web 应用（公共客户端） | 授权码 + PKCE，浏览器直接换码，见《无后端 Web 应用 OAuth2 接入文档》 |
| 存量 BackEndV3 会话 | 前端将令牌存入本地 `TCL_ACCESS_TOKEN`，可迁移旧缓存。需要重新获取令牌时，前端调用 BackEndV3 兑换接口，凭据从响应体返回，见《BackEndV3 与 TCL 令牌统一方案》 |
| 直连登录链路 | `POST /oauth2/direct-login`、`POST /oauth2/direct-user` 等直连接口 |

### 1.4 令牌过期与刷新

access_token 默认有效期 7200 秒。过期后再调用本文档接口会响应 `code=80001`。

- 业务后端持有 refresh_token 的接入方：调用 `POST /oauth2/token`（`grant_type=refresh_token`，须提交 `client_secret`）换取新的 access_token，见《加密客户端 OAuth2 接入文档》第 7 节。默认 refresh_token 为固定凭证，有效期内可反复刷新，本地无需替换；若客户端开启了轮转（`rotateRefreshToken=1`），刷新响应会额外返回 `refresh_token`，此时必须替换本地保存的旧值。刷新失败统一返回 `90009`。
- 刷新返回 `90009` 表示 refresh_token 已过期或被吊销，需清除本地令牌并重新发起授权。
- 由 BackEndV3 代持 refresh_token 的前端：带自签 token 调用 BackEndV3 的 `/auth/token/refresh`，由服务端代刷并回带新的 access_token。

### 1.5 响应格式

成功和业务错误均使用统一 JSON 结构：

```json
{
  "code": 200,
  "msg": "操作成功",
  "data": {}
}
```

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `code` | integer | 业务状态码，`200` 表示成功 |
| `msg` | string | 结果说明 |
| `data` | object / array / null | 响应数据 |

`/oauth2/ak-accounts/**` 的应用内失败一律返回 HTTP `200` + 业务码（含参数校验失败、限流与未绑定）；其他接口按全局约定，业务错误返回 HTTP `200`，请求参数校验失败可能返回 HTTP `400`。调用方应始终检查响应体中的 `code`，不能只判断 HTTP 状态码。

## 2. 游戏账号

```http
GET /oauth2/ak-accounts
Authorization: Bearer <access_token>
```

需要 `arknights-data.read`。返回当前 OAuth 用户可用的数据来源，包含森空岛自动导入的已绑定账号与个人存档。用户设置的默认来源（`defaultFlag=true`）排在最前，其余按最近一次变更时间倒序，不含干员正文。

### 2.1 成功响应

HTTP `200`：

```json
{
  "code": 200,
  "msg": "操作成功",
  "data": [
    {
      "akUid": "123456789",
      "source": "skland",
      "note": null,
      "defaultFlag": true,
      "createTime": "2026-09-20T10:00:00",
      "updateTime": "2026-09-28T18:30:00",
      "channelName": "官服",
      "channelMasterId": "1001",
      "nickName": "管理员"
    },
    {
      "akUid": "12345_1",
      "source": "third_party",
      "note": "主号",
      "defaultFlag": false,
      "createTime": "2026-09-26T21:15:00",
      "updateTime": "2026-09-27T21:15:00",
      "channelName": "",
      "channelMasterId": "",
      "nickName": ""
    }
  ]
}
```

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `akUid` | string | 森空岛条目为游戏账号 UID；个人存档为完整的 `subaccountUid` |
| `source` | string | 森空岛为 `skland`；个人存档为保存的建档来源，例如 `custom` 或 `third_party` |
| `note` | string / null | 授权用户为该森空岛账号或个人存档保存的备注，未填写时为 `null` |
| `defaultFlag` | boolean | 是否为用户设置的默认数据来源，默认条目排在列表首位 |
| `createTime` | string / null | 森空岛为绑定关系创建时间；个人存档为建档时间 |
| `updateTime` | string | 森空岛为该账号最近一次导入时间；个人存档为最近一次保存时间 |
| `channelName` | string | 渠道名称（如官服、B服），取自森空岛绑定列表；个人存档固定为空串 |
| `channelMasterId` | string | 渠道主账号标识；个人存档固定为空串 |
| `nickName` | string | 游戏内角色昵称；个人存档固定为空串 |

> 空串表示「尚未获取」，不代表昵称或渠道为空。存量账号在升级后首次上报之前会一直是空串（服务端不补拉历史数据），调用方请按「未知」兜底展示，例如回退显示 `akUid` 或「未获取到昵称」。

列表按令牌所属用户的森空岛绑定关系与个人存档返回条目。两者都为空时，`data` 为 `[]`。读取干员数据时传入所选条目的 `akUid` 和 `source`。未设置默认来源或默认来源已失效时，所有条目 `defaultFlag=false`，顺序回退为最近变更时间倒序。

### 2.2 失败响应

| HTTP 状态 | `code` | 含义 |
| --- | --- | --- |
| `200` | `80001` | access token 缺失、无效或已过期 |
| `200` | `80008` | 缺少 `arknights-data.read` |

### 2.3 设置默认数据来源

```http
POST /oauth2/ak-accounts/default/update
Authorization: Bearer <access_token>
Content-Type: application/json
```

需要 `arknights-data.write`。设置账号列表优先展示的条目。每个用户只保留一条默认偏好，重复设置直接覆盖。

```json
{
  "akUid": "123456789",
  "source": "skland"
}
```

| 字段 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `akUid` | string | 是 | 数据条目 UID：`skland` 为游戏账号 UID，`custom` 为本人的完整存档 UID，支持中文 |
| `source` | string | 是 | 所选账号列表条目的 `source`，例如 `skland`、`custom` 或 `third_party` |

设置语义：

- `source=skland` 要求 `akUid` 为当前令牌用户已绑定的游戏账号；
- 个人存档传完整存档 UID，并原样传所选条目的 `source`。例如 `{"akUid":"12345_1","source":"third_party"}`。来源不一致时返回 `10002`。
- 设置成功后，该条目在账号列表中 `defaultFlag=true` 并排在最前。读取该条目的干员数据时，传入它的 `akUid` 和 `source`。[游戏账号](#2-游戏账号) · [干员数据](#3-干员数据)

成功响应：

```json
{
  "code": 200,
  "msg": "操作成功",
  "data": null
}
```

失败响应：

| HTTP 状态 | `code` | 含义 |
| --- | --- | --- |
| `200` | `80001` | access token 缺失、无效或已过期 |
| `200` | `80008` | 缺少 `arknights-data.write`，或游戏账号不在当前令牌用户名下 |
| `200` | `10002` | `akUid` 格式非法、`source` 不受支持，或个人存档不存在 |

### 2.4 解除游戏账号绑定

```http
DELETE /oauth2/ak-accounts?akUid={akUid}
Authorization: Bearer <access_token>
```

需要 `arknights-data.write`。解除当前令牌用户与指定游戏账号的绑定。

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `akUid` | string | 是 | 游戏账号 UID，必须是当前令牌用户已绑定的账号 |

解绑语义：

- 删除当前令牌用户与该账号的绑定关系；
- 若用户默认来源恰好是该账号，同时清除默认偏好，账号列表恢复按最近变更时间倒序排列；
- 干员、物品、皮肤和 `player/info` 快照按 `ak_uid` 共享，解绑后仍保留；
- 解绑后当前令牌用户无法再读取该账号的数据，重新导入会重新建立绑定；
- 个人存档通过存档删除接口管理。

成功响应同 [2.3](#23-设置默认数据来源)。

失败响应：

| HTTP 状态 | `code` | 含义 |
| --- | --- | --- |
| `200` | `80001` | access token 缺失、无效或已过期 |
| `200` | `80008` | 缺少 `arknights-data.write`，或游戏账号不在当前令牌用户名下 |
| `200` | `10002` | `akUid` 未携带或格式非法 |

### 2.5 更新档案备注

```http
POST /oauth2/ak-accounts/note/update
Authorization: Bearer <access_token>
Content-Type: application/json

{"akUid":"12345_1","source":"third_party","note":"主号"}
```

需要 `arknights-data.write`。三个字段均必填。`akUid` 和 `source` 原样取自账号列表。`skland` 更新令牌用户的森空岛绑定备注，其他来源更新本人的已有个人存档，来源须与建档时一致。`note` 最多 255 个字符，传 `""` 清空，不能传 `null`。

```json
{"code":200,"msg":"操作成功","data":{"akUid":"12345_1","source":"third_party","note":"主号"}}
```

清空后 `data.note` 为 `null`。账号列表会显示新备注，档案的 `updateTime` 保持不变。

缺少写权限或未绑定指定森空岛账号时返回 `80008`。参数校验失败、个人存档不存在或来源不一致时返回 `10002`。

## 3. 干员数据

```http
GET /oauth2/ak-accounts/operators?akUid={akUid}&source={source}
Authorization: Bearer <access_token>
```

需要 `arknights-data.read`。返回该数据条目中已持有（`owned=1`）的干员数据，星级筛选由调用方完成。`owned=0` 的记录仍会保存，但不出现在读取结果中。数据来源由 `source` 决定：

- 自动导入数据（`source=skland`）要求 `akUid` 为当前令牌用户已绑定的游戏账号 UID。
- 个人存档传列表返回的完整存档 UID 和建档来源。服务检查存档归属和来源，来源不一致返回 `10002`。

### 3.1 查询参数

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `akUid` | string | 是 | 数据条目 UID。自动数据传游戏账号 UID，手动数据传完整存档 UID |
| `source` | string | 是 | 所选账号列表条目的来源，个人存档可为 `custom` 或自定义平台标识 |

### 3.2 成功响应

HTTP `200`，并携带响应头 `Cache-Control: private, no-cache`：

```json
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "akUid": "123456789",
    "items": [
      {
        "id": "char_002_amiya",
        "recordId": 90001,
        "owned": 1,
        "rarity": 5,
        "level": 80,
        "evolvePhase": 2,
        "mainSkillLevel": 7,
        "skill1": 7,
        "skill2": 10,
        "skill3": 0,
        "equipX": 3,
        "equipY": 0,
        "equipD": 0,
        "equipA": 0,
        "equipB": 0,
        "potentialRank": 2
      }
    ]
  }
}
```

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `akUid` | string | 游戏账号 UID |
| `items` | array | 已持有干员记录列表，无数据时为空数组 |
| `items[].id` | string | 稳定干员编码，业务关联请使用该字段 |
| `items[].recordId` | integer | 数据库自增行 ID，仅供排查 |
| `items[].owned` | integer | 是否持有；读取结果只包含已持有干员，恒为 `1` |
| `items[].rarity` | integer | 干员星级，`0` 表示未提供 |
| `items[].level` | integer | 干员等级 |
| `items[].evolvePhase` | integer | 精英化阶段 |
| `items[].mainSkillLevel` | integer | 基础技能等级 |
| `items[].skill1` / `skill2` / `skill3` | integer | 技能等级或状态 |
| `items[].equipX` / `equipY` / `equipD` / `equipA` / `equipB` | integer | 各模组数值 |
| `items[].potentialRank` | integer | 潜能等级（不是星级） |

全部数值字段始终返回数字，不会返回 `null`。

### 3.3 失败响应

| HTTP 状态 | `code` | 含义 |
| --- | --- | --- |
| `200` | `80001` | access token 缺失、无效或已过期 |
| `200` | `80008` | 缺少 `arknights-data.read`，或该游戏账号不在当前用户名下 |
| `200` | `10002` | `akUid` 或 `source` 缺失或空白、`akUid` 格式非法、`source` 不受支持，或本人存档不存在 |

查询他人账号与查询不存在的账号返回同一个 `80008`，服务端不区分、不暴露账号是否存在。

## 4. 全量读取物品存量

```http
GET /oauth2/ak-accounts/items?akUid={akUid}
Authorization: Bearer <access_token>
```

需要 `arknights-data.read`。返回该游戏账号最近一次上报的完整物品快照。物品仅按游戏账号读取，`akUid` 必须是当前令牌用户名下的游戏账号。

### 4.1 查询参数

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `akUid` | string | 是 | 游戏账号 UID，不超过 32 位可见 ASCII 字符 |

### 4.2 成功响应

HTTP `200`，并携带响应头 `Cache-Control: private, no-cache`：

```json
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "akUid": "123456789",
    "items": [
      {
        "itemId": "3001",
        "count": 111
      },
      {
        "itemId": "3003",
        "count": 5
      }
    ],
    "updateTime": "2026-11-02T12:00:00"
  }
}
```

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `akUid` | string | 游戏账号 UID |
| `items` | array | 物品记录列表，无数据时为空数组 |
| `items[].itemId` | string | 稳定物品编码 |
| `items[].count` | integer | 物品数量 |
| `updateTime` | string / null | 最近一次携带 `items` 的上传时间；该账号从未上报过物品时为 `null` |

### 4.3 失败响应

| HTTP 状态 | `code` | 含义 |
| --- | --- | --- |
| `200` | `80002` | access token 缺失、无效或已过期 |
| `200` | `80003` | 缺少 `arknights-data.read` 授权 |
| `200` | `80008` | 该游戏账号不在当前令牌用户名下 |
| `200` | `10002` | `akUid` 未携带或格式非法 |
| `200` | `40001` | 服务端内部错误 |

查询他人账号与查询不存在的账号返回同一个 `80008`，服务端不区分、不暴露账号是否存在。

## 5. 保存角色信息与干员数据

```http
POST /oauth2/ak-accounts/operators/save
Content-Type: application/json
Authorization: Bearer <access_token>
```

需要 `arknights-data.write`。`source` 精确等于 `skland` 时按 `playerInfo.akUid` 保存森空岛账号数据，首次上传会建立绑定。其他非空白 `source` 按 `subaccountInfo.subaccountUid` 保存到当前用户已有的个人存档。请求体和响应结构与 `POST /user/ak-accounts/operators/save` 一致。

长期脚本也可调用 `POST /pat/ak-accounts/operators/save`，将鉴权凭证替换为具备 `arknights-data.write` 的 PAT。请求体、响应与保存逻辑相同。写入目标由请求体指定，个人存档归属按 PAT 所属用户校验。详见 [PAT 接口文档第 7.5 节](../pat/PAT接口文档.md#75-post-patak-accountsoperatorssave上传明日方舟干员数据)。

### 5.1 请求字段

完整请求体上限为 10 MiB（10,485,760 字节），包含转义和空白，分块上传同样受限。下列数组按每次请求计数。任一上限超出即整次拒绝，返回 `10002`，不截断、不写入，也不占用账号的 2 秒上传名额。请勿把完整皮肤集合拆成多次提交，每次非空提交都会对齐整套皮肤。

| 字段 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `source` | string | 是 | 非空白上传来源标识。精确等于 `skland` 时走森空岛，其他值走个人存档 |
| `subaccountInfo` | object | 个人存档必填 | 目标个人存档信息 |
| `subaccountInfo.subaccountUid` | string | 个人存档必填 | 当前用户已有的完整存档 UID，例如 `12345_1` |
| `playerInfo` | object | 森空岛必填 | 目标游戏账号信息 |
| `playerInfo.akUid` | string | 森空岛必填 | 目标游戏账号 UID，不超过 32 位可见 ASCII 字符 |
| `playerInfo.channelName` | string | 否 | 渠道名称（森空岛 `bindingList.channelName`，如官服、B服），最长 64 字符 |
| `playerInfo.channelMasterId` | string | 否 | 渠道主账号标识（森空岛 `bindingList.channelMasterId`），最长 64 字符 |
| `playerInfo.nickName` | string | 否 | 游戏内角色昵称（森空岛 `bindingList.nickName`），最长 64 字符 |
| `operators` | array | 是 | 干员数组，所有来源均为 1 至 1,000 条 |
| `operators[].id` | string | 是 | 稳定干员编码，1-64 位可见 ASCII 字符 |
| `operators[].owned` | integer | 否 | 是否持有，0~1。缺省时森空岛按 `1`，个人存档按 `0` |
| `operators[].rarity` | integer | 否 | 干员星级，0~6 |
| `operators[].level` | integer | 否 | 干员等级，0~65535 |
| `operators[].evolvePhase` | integer | 否 | 精英化阶段，0~255 |
| `operators[].mainSkillLevel` | integer | 否 | 基础技能等级，0~255 |
| `operators[].skill1` / `skill2` / `skill3` | integer | 否 | 技能等级或状态，0~255 |
| `operators[].equipX` / `equipY` / `equipD` / `equipA` / `equipB` | integer | 否 | 各模组数值，0~255 |
| `operators[].potentialRank` | integer | 否 | 潜能等级，0~255 |
| `items` | array | 否 | 森空岛物品存量数组，最多 3,000 条，序列化后不超过 2 MiB。省略或空数组表示本次不上报 |
| `items[].itemId` | string | 是 | 稳定物品编码，1-64 位可见 ASCII 字符 |
| `items[].count` | integer | 是 | 物品数量，非负整数，最大 18 位十进制 |
| `skins` | array | 否 | 森空岛完整皮肤集合，最多 2,000 条。非空时按 `skinId` 对齐，`gainTs` 为可选 Unix 秒 |
| `playerData` | string | 否 | 森空岛 `player/info` 文本，最多 2,000,000 个字符。非空时整段覆盖 |

数值字段可以省略、传 `null` 或空字符串，服务端统一按 `0` 落库（与显式传 `0` 等价，**不表示沿用旧值**）；`owned` 按来源使用表中的默认值。负数或超出上述范围会返回 `code=10002`。

`playerInfo` 的三个账号展示字段最长 64 字符，省略或传 `null` 时**沿用绑定关系中的已有值**，显式传空串才会清空；首次建立绑定且未上报时落空串。它们只用于账号列表展示，不参与归属校验。

### 5.2 请求示例

```json
{
  "source": "skland",
  "playerInfo": {
    "akUid": "123456789",
    "channelName": "官服",
    "channelMasterId": "1001",
    "nickName": "管理员"
  },
  "operators": [
    {
      "id": "char_002_amiya",
      "owned": 1,
      "rarity": 5,
      "level": 80,
      "evolvePhase": 2,
      "mainSkillLevel": 7,
      "skill1": 7,
      "skill2": 10,
      "skill3": 0,
      "equipX": 3,
      "equipY": 0,
      "equipD": 0,
      "equipA": 0,
      "equipB": 0,
      "potentialRank": 2
    }
  ],
  "items": [
    {
      "itemId": "3001",
      "count": 111
    }
  ]
}
```

个人存档上传示例（先创建 `12345_1`）：

```json
{
  "source": "third_party",
  "subaccountInfo": { "subaccountUid": "12345_1" },
  "operators": [{ "id": "char_002_amiya", "owned": 1, "level": 80 }]
}
```

### 5.3 保存语义

- 个人存档须先通过 `/profiles` 创建。写入按当前用户定位，上传他人存档返回 `80008`，本人存档不存在返回 `10002`。个人存档请求携带非空 `items`、`skins` 或 `playerData` 时也返回 `10002`。
- 上传时若同时提供两个目标对象，服务按 `source` 选择目标。上传会保留存档原有的建档来源。读取个人存档和设置默认来源时，原样传账号列表返回的 `akUid` 和 `source`。
- 传入的干员 `id` 已存在则按属性（含 `owned`）比较后更新，不存在则新增；**请求中未出现的干员不会被删除**，需要删除请走用户侧接口。
- `items` 与干员数据在同一事务内保存：物品为全量快照，携带 `items` 即整体覆盖该账号的物品数据；`items` 省略或为空数组时已有物品数据保持不变。
- 同一个请求中的干员 `id` 不能重复，物品 `itemId` 也不能重复，重复返回 `code=10002`。
- 当前用户首次上传某个游戏账号时直接建立绑定关系，无需预先绑定。
- `playerInfo.channelName` / `channelMasterId` / `nickName` 随绑定关系一起保存：本次上报即覆盖，未上报沿用旧值；同一游戏账号被多个用户绑定时各自保留一份，账号列表只返回当前令牌用户那一条。
- 这三个字段采用**自然回填**：服务端不主动补拉森空岛历史绑定列表，也不提供单独的补数接口。请接入方在每次保存时都尽量带上这三个字段，存量账号会在下一次导入时补齐；长期不导入的账号会一直保持空串。省略或传 `null` 只沿用旧值，不会抹掉已经回填的内容。
- 同一游戏账号 2 秒内只接受一次保存请求，命中限流返回 `code=30006`，建议等待秒数在 `data.retryAfterSeconds` 中。

### 5.4 成功响应

HTTP `200`：

```json
{
  "code": 200,
  "msg": "操作成功",
  "data": {
    "createdCount": 1,
    "updatedCount": 2,
    "unchangedCount": 3
  }
}
```

| 字段 | 类型 | 说明 |
| --- | --- | --- |
| `createdCount` | integer | 新增记录数 |
| `updatedCount` | integer | 属性实际变化并更新的记录数 |
| `unchangedCount` | integer | 与已存数据完全相同、未写库的记录数 |

三项之和等于本次请求传入的干员记录数。

### 5.5 失败响应

| HTTP 状态 | `code` | 含义 | 处理建议 |
| --- | --- | --- | --- |
| `200` | `80001` | access token 缺失、无效或已过期 | 刷新或重新获取 access token |
| `200` | `80008` | 缺少 `arknights-data.write` 或存档不属于当前用户 | 补齐权限或改用本人存档 |
| `200` | `10002` | 字段缺失、越界、重复干员，或个人存档不存在、携带附加数据 | 修正请求或先创建存档 |
| `200` | `30006` | 该游戏账号上传过于频繁 | 按 `data.retryAfterSeconds` 等待后重试 |
| `200` | `30008` | 明日方舟与终末地共享的上传队列已满或等待超时 | 稍后重试 |
| `200` | `40003` | 限流服务不可用 | 稍后重试 |
| `200` | `40004` | 干员数据保存冲突 | 重试整个请求 |
| `200` | `40001` | 服务端内部错误 | 稍后重试并保留请求信息 |

限流响应示例：

```json
{
  "code": 30006,
  "msg": "该游戏账号上传过于频繁，请稍后再试",
  "data": {
    "retryAfterSeconds": 2
  }
}
```

## 6. 个人存档干员数据

每个用户可以新建多份个人存档，每份独立维护干员数据。个人存档和森空岛导入的两侧字段一致，均包含 `owned`（是否持有）；区别仅在缺省值：自动导入缺省按 `1`，个人存档缺省按 `0`。两侧读取时均只返回 `owned=1` 的记录。用户身份始终取自 access_token，不能通过请求参数指定。

读取个人存档使用 [3. 干员数据](#3-干员数据)，原样传入 `GET /oauth2/ak-accounts` 返回的 `akUid` 和 `source`，响应结构为 `data.akUid` 和 `data.items`。

**存档管理**

| 操作 | 请求示例（当前酸橙云账号为 `12345`） | 成功结果 |
| --- | --- | --- |
| 创建或获取 | `POST /oauth2/ak-accounts/profiles`，JSON 请求体 `{"subaccountUid":"12345_1","source":"custom","note":"主号"}` | `code=200`，`data` 包含 `subaccountUid` 和 `source` |
| 上传 | `POST /oauth2/ak-accounts/operators/save`，JSON 请求体 `{"source":"custom","subaccountInfo":{"subaccountUid":"12345_1"},"operators":[{"id":"char_002_amiya","owned":1,"level":10}]}` | 返回新增、更新和未变更数量 |
| 删除个人存档 | `DELETE /oauth2/ak-accounts/profiles?akUid=12345_1&source=custom` | `code=200`，删除个人存档、干员明细和指向该存档的默认偏好 |
| 解除森空岛绑定 | `DELETE /oauth2/ak-accounts/profiles?akUid=123456789&source=skland` | `code=200`，删除令牌所属用户的绑定和指向该账号的默认偏好，保留共享游戏数据 |

删除时使用账号列表返回的 `akUid` 和 `source`，查询参数按 UTF-8 编码。只有精确的 `skland` 走解绑，其他来源须和个人存档的来源一致。个人存档也可以沿用 `?subaccountUid=12345_1`，两种传参方式不能混用。

新建时推荐发送 JSON 对象 `{}`，也可以传 `source` 和 `note`。省略 `subaccountUid` 时，服务端按当前账号串行分配第一个可用的数字后缀（0 至 9）。不同来源的个人存档共用这 10 个位置，森空岛绑定不占位。满额返回 `10003`。后续上传使用返回的 `subaccountUid` 和实际 `source`。

每次自动分配请求都表示新建一份档案。若超时或断网，先刷新账号列表并核对结果，不自动重发创建请求。兼容旧客户端显式指定 `subaccountUid`，服务端校验其归属，新建时后缀仍限一位半角数字。已有存档继续使用原 UID。

新建时可通过 `source` 指定建档来源，支持 1 至 32 位字母、数字、下划线或连字符，省略时为 `custom`。`skland` 保留给森空岛，新建存档使用该来源时返回 `10002`。历史上使用了 `skland` 的个人存档在账号列表中显示为 `custom`，可按列表值读取或设默认。

显式指定存档 UID 时，首次调用创建存档，后续对同一 UID 调用则返回已有存档。两种情况均返回实际保存的建档来源，例如 `{"code":200,"msg":"操作成功","data":{"subaccountUid":"12345_1","source":"custom"}}`。已有存档沿用原来的建档来源和备注。

创建接口按 `subaccountUid` 限流。通过 UID 格式和归属校验的请求占用 10 秒名额，同一 UID 在 OAuth 和用户入口共用名额，包括请求获取已有存档的情况。超限返回 `code=30007` 和 `data.retryAfterSeconds=10`。

`note` 为可选备注，最多 255 个字符。创建时一并保存，后续通过账号列表返回。

创建、上传和删除都需要 `arknights-data.write`。

| 失败请求示例 | 业务响应 |
| --- | --- |
| 上传至尚未创建的 `12345_9` | `10002`，个人存档不存在 |
| 上传时缺少 `subaccountInfo.subaccountUid` | `10002`，参数校验失败 |
| 登录账号 `67890` 上传至 `12345_1` | `80008`，不能访问其他账号的存档 |

### 6.1 保存个人存档

调用 `POST /oauth2/ak-accounts/operators/save`，传 `source: "custom"`、`subaccountInfo.subaccountUid` 和 `operators`。见[统一上传请求示例](#52-请求示例)。

`owned` 缺省为 `0`，读取已持有干员时只返回 `owned=1` 的记录。游戏账号上传限流适用于森空岛分支。写入统计见[成功响应](#54-成功响应)。

### 6.2 失败响应

参见[统一上传的失败响应](#55-失败响应)。

## 7. 常见错误总览

| `code` | 含义 | 出现场景 |
| --- | --- | --- |
| `80001` | 未登录或登录已失效 | access token 缺失、无效或已过期 |
| `80008` | 无权限操作 | 缺少所需 scope，或游戏账号不在当前用户名下 |
| `10002` | 参数校验失败 | 请求字段缺失、格式错误或数值越界 |
| `30006` | 该游戏账号上传过于频繁 | 仅保存接口，等待秒数见 `data.retryAfterSeconds` |
| `30007` | 该存档创建过于频繁 | 仅创建或获取存档接口，等待秒数见 `data.retryAfterSeconds` |
| `30008` | 游戏数据上传繁忙 | 仅保存接口，请稍后重试 |
| `40003` | 限流服务不可用 | 稍后重试 |
| `40004` | 干员数据保存冲突，请重试 | 重试整个请求 |
| `40001` | 系统繁忙，请稍后再试 | 稍后重试并保留请求信息 |

完整错误码见《错误码参考》。
