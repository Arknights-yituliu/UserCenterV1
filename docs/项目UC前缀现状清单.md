# UC 前缀现状清单

核对日期：2026-11-21。当前后端仍识别或读写 **12 项** UC 名称：**2 个 HTTP 请求头、1 个请求参数、9 类 Redis 键**。另有 **2 个浏览器侧名称**见于接入文档。按后端和接入文档合计是 **14 项**，其中浏览器侧实现不在本仓库，无法据此确认外部前端的实际读写。

计数按不同的接口名称或 Redis 键模板去重。同一名称在调用方、注释、Lua、测试、文档中的重复引用只计一次。范围覆盖当前工作树的 Java、SQL、Lua、构建文件、测试、项目规则、README、接入文档及归档。YAML 只核对 `application-test.yml`。本地历史方案另列，未检查线上 Redis、外部客户端、构建产物、日志或凭据文件。

## 一、文档中的 UC

### 接入文档中的浏览器名称（2 项）

| 名称 | 所在流程 | 仓库内证据 |
| --- | --- | --- |
| `UC_ACCESS_TOKEN` | 游戏数据接入。文档描述前端本地缺少此令牌时，调用 BackEndV3 兑换接口。 | [OAuth 游戏数据接口文档](oauth/OAuth游戏数据接口文档.md) 第 42 行 |
| `uc.oauth.pkce` | 无后端 Web 应用发起 OAuth 授权时，示例用作 `sessionStorage` 的键，保存 PKCE 在途状态。 | [无后端 Web 应用 OAuth2 接入文档](oauth/无后端Web应用OAuth2接入文档.md) 第 82 行 |

### 接口说明、命名规则与历史资料

| 来源 | 名称及判断 |
| --- | --- |
| 接口说明 | `uc_token` 出现在令牌直签文档第 53、82 行，用于说明请求体无需传这个参数。现有请求解析代码中没有同名字段。[原文](oauth/OAuth令牌直签接口文档.md) |
| 历史 Redis 名称 | 14 类短期键已切到 `tcl:`。历史 `uc:` 后缀包括 `code:`、`login:fail:`、`lock:`、`rate:`、`oauth:code:`、`oauth:code:used:`、`oauth:ticket:`、`oauth:ticket:used:`、`oauth:consent:`、`oauth:consent:used:`、`oauth:direct:channel:`、`oauth:direct:ticket:`、`oauth:direct:used:`、`oauth:migrate:nonce:`。 |
| 历史替换文档与现行规则 | Git 历史中的两份替换文档（当前工作树已删除）记录过旧示例名 `UC_BASE_URL`、`UC_SESSION_TOKEN`、`<uc-host>`、旧局部变量 `ucToken`、`ucTicket` 及旧 Redis 名称。根目录 `AGENTS.md` 记录了 9 类保留键的命名约定。历史路径为 `docs/UC缩写替换为TCL清单.md` 和 `docs/UC缩写替换代码明细.md`。[项目规则](../AGENTS.md) |
| 本机 Git 忽略的历史材料 | `.yama/账户邮箱密码登录方式接入文档.md` 第 56 行有 `UC-App-Id`。其他本地方案还提到 `UC-Access-Token`、`UC-Service-Token`、`UC-Token-Expires-In`、`UC-Token-Scope`、`UC_OAUTH_MIGRATE_VERIFY_KEYS`、`uc_oauth_state`、`uc_oauth_verifier`、`ucBaseUrl`、`ucSessionToken`、`UcMigrateClient`、`UcTokenIntrospector` 和 `uc-test.vue` 等名称。它们可解释全盘搜索结果，当前仓库的后端实现未定义这些名称。 |

### 文档位置

README 和接口文档也会引用后端的兼容名称与 Redis 键。例如，`UC-Token` 同时出现在接口说明和请求解析代码中，按一个名称计数。下表列出相关文档，本清单自身不参与统计。

| 目录 | 文件 |
| --- | --- |
| 根目录 | [README.md](../README.md) |
| docs | [API.md](API.md) |
| docs/archive | [PAT改造方案-最终版.md](archive/PAT改造方案-最终版.md)、[PAT落地核对报告.md](archive/PAT落地核对报告.md)、[PAT消费端接口设计.md](archive/PAT消费端接口设计.md) |
| docs/oauth | [无后端Web应用OAuth2接入文档.md](oauth/无后端Web应用OAuth2接入文档.md)、[OAuth2客户端管理文档.md](oauth/OAuth2客户端管理文档.md)、[OAuth2与标准协议差距清单.md](oauth/OAuth2与标准协议差距清单.md)、[OAuth令牌直签接口文档.md](oauth/OAuth令牌直签接口文档.md)、[OAuth用户资料接口文档.md](oauth/OAuth用户资料接口文档.md)、[OAuth游戏数据接口文档.md](oauth/OAuth游戏数据接口文档.md) |
| docs/pat | [PAT接口文档.md](pat/PAT接口文档.md)、[PAT整体架构.md](pat/PAT整体架构.md) |
| docs/user | [认证接口文档.md](user/认证接口文档.md)、[用户排班表接口文档.md](user/用户排班表接口文档.md)、[用户配置接口文档.md](user/用户配置接口文档.md)、[用户授权权限管理接口文档.md](user/用户授权权限管理接口文档.md)、[用户授权应用管理接口文档.md](user/用户授权应用管理接口文档.md)、[用户游戏数据接口文档.md](user/用户游戏数据接口文档.md)、[账户注销接口文档.md](user/账户注销接口文档.md)、[终末地玩家数据接口文档.md](user/终末地玩家数据接口文档.md)、[终末地寻访记录接口文档.md](user/终末地寻访记录接口文档.md) |

## 二、代码中的 UC

### 后端接口兼容名（3 项）

| 旧名称 | 现用名称 | 后端使用位置与行为 |
| --- | --- | --- |
| `UC-Token` | `TCL-Token` | 用户会话、OAuth 和 PAT 拦截器共用令牌解析逻辑；退出登录、OAuth 登录用户解析也会调用。优先取 `Authorization: Bearer`，否则读取新旧自定义头。各入口仍按各自规则校验令牌。 |
| `UC-Client-Id` | `TCL-Client-Id` | 主站注册和登录读取来源客户端 ID，写入新会话。两种头都缺失或为空时，接口返回 `10001`。 |
| `uc_ticket` | `tcl_ticket` | OAuth 跨站登录兼容的查询或表单参数。授权流程用它解析登录身份，接收旧参数名时仍从 `tcl:` 票据键取值。 |

同一项进入新旧名兼容解析时，值会先去除首尾空白。两者均非空且不同，返回 `10001`；只有旧名有值时仍可使用。[兼容解析](../src/main/java/com/orange/common/util/RequestUtil.java) · [注册与登录](../src/main/java/com/orange/controller/user/AuthController.java) · [OAuth 授权入口](../src/main/java/com/orange/controller/oauth/OAuthController.java) · [票据兼容测试](../src/test/java/com/orange/service/impl/OAuthTokenServiceImplTest.java)

### 后端 Redis 键（9 类）

| 键模板 | 用途 |
| --- | --- |
| `uc:token:{token}` | 主站会话，按 token 查询 UID、来源客户端和创建时间。 |
| `uc:uid:session:{uid}` | 用户名下的主站会话集合，用于批量踢下线。 |
| `uc:oauth:access:{token}` | OAuth access token 记录。 |
| `uc:oauth:refresh:{token}` | OAuth refresh token 记录。 |
| `uc:uid:oauth:{uid}` | 用户名下的 OAuth access 和 refresh token 集合。 |
| `uc:oauth:family:{familyId}` | 同一令牌家族的成员集合，用于整族吊销。 |
| `uc:oauth:refresh:used:{oldToken}` | 旧 refresh token 的轮转记录，用于识别重放。 |
| `uc:oauth:refresh:next:{oldToken}` | 保存换发出的 refresh token，供宽限期内重试取回。 |
| `uc:oauth:migrate:current:{clientId}:{uid}` | 按客户端和用户定位上一轮迁移签发的 refresh token，重复兑换时撤销旧凭证。 |

`GET /user/sessions` 中写死的扫描模式 `uc:token:*` 对应第一行。Lua 脚本中的键名说明、SQL 的 PAT 注释也都指向已有键族。[统一键定义](../src/main/java/com/orange/common/util/RedisKeyUtil.java) · [会话扫描](../src/main/java/com/orange/service/impl/UserServiceImpl.java) · [刷新轮转脚本](../src/main/resources/scripts/oauth-refresh-rotate.lua) · [迁移兑换脚本](../src/main/resources/scripts/oauth-migrate-issue.lua)

### 测试与配置核对

| 来源 | 名称及判断 |
| --- | --- |
| Java 测试 | `RequestUtilTest`、`UserAuthInterceptorTest`、`AuthControllerTest`、`PatEfPlayerDataMvcTest`、`OAuthTokenServiceImplTest` 覆盖旧头、旧参数、会话键或冲突处理。最后一个测试对 `uc:oauth:ticket:…` 使用 `never()`，验证旧票据键不会被读取。 |
| 数据库、Java 命名、路由与配置 | 已核对的 SQL 中没有 UC 前缀的表或列，Java 中没有 UC 前缀的类或包，也未发现 UC 前缀的接口路径。`pom.xml` 和 `application-test.yml` 未发现 UC 业务配置项。其余环境 YAML 未读取。项目全称 `UserCenter`、库名 `user_center`、既有 `tlc` 标识分别沿用各自拼写。 |

### 代码位置

| 目录 | 文件 |
| --- | --- |
| src/main/java/com/orange/common/util | [RedisKeyUtil.java](../src/main/java/com/orange/common/util/RedisKeyUtil.java)、[RequestUtil.java](../src/main/java/com/orange/common/util/RequestUtil.java) |
| src/main/java/com/orange/controller/oauth | [OAuthController.java](../src/main/java/com/orange/controller/oauth/OAuthController.java) |
| src/main/java/com/orange/controller/user | [AuthController.java](../src/main/java/com/orange/controller/user/AuthController.java) |
| src/main/java/com/orange/entity/dto | [SessionInfo.java](../src/main/java/com/orange/entity/dto/SessionInfo.java) |
| src/main/java/com/orange/entity/po | [TlcPat.java](../src/main/java/com/orange/entity/po/TlcPat.java) |
| src/main/java/com/orange/interceptor | [UserAuthInterceptor.java](../src/main/java/com/orange/interceptor/UserAuthInterceptor.java) |
| src/main/java/com/orange/service | [OAuthTokenService.java](../src/main/java/com/orange/service/OAuthTokenService.java) |
| src/main/java/com/orange/service/impl | [AuthServiceImpl.java](../src/main/java/com/orange/service/impl/AuthServiceImpl.java)、[OAuthTokenServiceImpl.java](../src/main/java/com/orange/service/impl/OAuthTokenServiceImpl.java)、[PatServiceImpl.java](../src/main/java/com/orange/service/impl/PatServiceImpl.java)、[UserServiceImpl.java](../src/main/java/com/orange/service/impl/UserServiceImpl.java) |
| src/main/resources/db | [schema-user.sql](../src/main/resources/db/schema-user.sql) |
| src/main/resources/scripts | [oauth-migrate-issue.lua](../src/main/resources/scripts/oauth-migrate-issue.lua)、[oauth-refresh-issue.lua](../src/main/resources/scripts/oauth-refresh-issue.lua)、[oauth-refresh-rotate.lua](../src/main/resources/scripts/oauth-refresh-rotate.lua) |
| src/test/java/com/orange/common/util | [RequestUtilTest.java](../src/test/java/com/orange/common/util/RequestUtilTest.java) |
| src/test/java/com/orange/controller/pat | [PatEfPlayerDataMvcTest.java](../src/test/java/com/orange/controller/pat/PatEfPlayerDataMvcTest.java) |
| src/test/java/com/orange/controller/user | [AuthControllerTest.java](../src/test/java/com/orange/controller/user/AuthControllerTest.java) |
| src/test/java/com/orange/interceptor | [UserAuthInterceptorTest.java](../src/test/java/com/orange/interceptor/UserAuthInterceptorTest.java) |
| src/test/java/com/orange/service/impl | [OAuthTokenServiceImplTest.java](../src/test/java/com/orange/service/impl/OAuthTokenServiceImplTest.java) |
