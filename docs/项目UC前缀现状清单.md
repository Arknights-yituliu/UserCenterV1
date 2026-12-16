# UC 前缀现状清单

核对日期为 2026-11-29。当前后端保留 **3 个 UC 兼容名**。前端令牌已使用 `TCL_ACCESS_TOKEN`，旧键 `UC_ACCESS_TOKEN` 用于迁移和清理。PKCE 指南仍使用 `uc.oauth.pkce`。`RedisKeyUtil` 定义的 **23 个 Redis 键前缀**均为 `tcl:`。

扫描范围为当前工作树中实际存在的 Git 跟踪文件和未忽略的未跟踪文件。本清单自身、Git 历史及其他环境配置不计入扫描。YAML 仅扫描 `application-test.yml`。浏览器侧另核对了本地检出的 `frontend-v2-plus` 令牌实现和 `user-center-frontend-v1` 接入指南。

## 后端仍接受的兼容名（3 项）

令牌解析优先使用 `Authorization: Bearer`。同一项的新旧名称同时提供且非空值不一致时返回 `10001`。

| 名称 | 原文截取 | 文件位置 |
| --- | --- | --- |
| `UC-Token` | `request.getHeader("UC-Token"), "TCL-Token / UC-Token");` | [RequestUtil.java:53](../src/main/java/com/orange/common/util/RequestUtil.java#L53) |
| `UC-Client-Id` | `request.getHeader("UC-Client-Id"), "TCL-Client-Id / UC-Client-Id");` | [RequestUtil.java:59](../src/main/java/com/orange/common/util/RequestUtil.java#L59) |
| `uc_ticket` | `request.getParameter("uc_ticket"), "tcl_ticket / uc_ticket");` | [RequestUtil.java:65](../src/main/java/com/orange/common/util/RequestUtil.java#L65) |

## 浏览器存储键

| 名称 | 原文截取 | 文件位置 |
| --- | --- | --- |
| `TCL_ACCESS_TOKEN` | 前端将令牌存入本地 `TCL_ACCESS_TOKEN`，可迁移旧缓存。 | [docs/oauth/OAuth游戏数据接口文档.md:42](oauth/OAuth游戏数据接口文档.md#L42)、`frontend-v2-plus/src/utils/user/tclToken.js:14` |
| `UC_ACCESS_TOKEN` | `const LEGACY_TOKEN_KEY = "UC_ACCESS_TOKEN";` | `frontend-v2-plus/src/utils/user/tclToken.js:17` |
| `uc.oauth.pkce` | `sessionStorage.setItem("uc.oauth.pkce", JSON.stringify({` | [docs/oauth/无后端Web应用OAuth2接入文档.md:82](oauth/无后端Web应用OAuth2接入文档.md#L82)、`user-center-frontend-v1/src/pages/account/oauth-web-guide.vue:179`、`user-center-frontend-v1/src/classic-pages/account/oauth-web-guide.vue:179` |

## 接口文档中的兼容说明

| 名称 | 原文截取 | 文件位置 |
| --- | --- | --- |
| `UC-Token`、`UC-Client-Id`、`uc_ticket` | 示例统一使用 `TCL-Token`、`TCL-Client-Id`、`tcl_ticket`；对应入口仍接受旧名称 `UC-Token`、`UC-Client-Id`、`uc_ticket`。 | [README.md:3](../README.md#L3)<br>[docs/API.md:3](API.md#L3)<br>[docs/oauth/OAuth2客户端管理文档.md:3](oauth/OAuth2客户端管理文档.md#L3)、[docs/oauth/OAuth2与标准协议差距清单.md:3](oauth/OAuth2与标准协议差距清单.md#L3)、[docs/oauth/OAuth令牌直签接口文档.md:3](oauth/OAuth令牌直签接口文档.md#L3)、[docs/oauth/OAuth用户资料接口文档.md:3](oauth/OAuth用户资料接口文档.md#L3)<br>[docs/pat/PAT接口文档.md:3](pat/PAT接口文档.md#L3)<br>[docs/user/认证接口文档.md:3](user/认证接口文档.md#L3)、[docs/user/用户排班表接口文档.md:3](user/用户排班表接口文档.md#L3)、[docs/user/用户配置接口文档.md:3](user/用户配置接口文档.md#L3)、[docs/user/用户授权权限管理接口文档.md:3](user/用户授权权限管理接口文档.md#L3)、[docs/user/用户授权应用管理接口文档.md:3](user/用户授权应用管理接口文档.md#L3)、[docs/user/用户游戏数据接口文档.md:3](user/用户游戏数据接口文档.md#L3)、[docs/user/终末地玩家数据接口文档.md:3](user/终末地玩家数据接口文档.md#L3)、[docs/user/终末地寻访记录接口文档.md:3](user/终末地寻访记录接口文档.md#L3) |
| `UC-Token` | 两个接口也支持 `TCL-Token`（兼容 `UC-Token`）。 | [docs/user/账户注销接口文档.md:24](user/账户注销接口文档.md#L24) |
| `uc_token` | **不需要也不接受** `uc_token` 参数 | [docs/oauth/OAuth令牌直签接口文档.md:82](oauth/OAuth令牌直签接口文档.md#L82) |

## 后端注释与提示

| 名称 | 原文截取 | 文件位置 |
| --- | --- | --- |
| `UC-Token` | `TCL-Token（兼容 UC-Token）` | [RequestUtil.java:42](../src/main/java/com/orange/common/util/RequestUtil.java#L42)<br>[OAuthController.java:44](../src/main/java/com/orange/controller/oauth/OAuthController.java#L44)、[OAuthController.java:136](../src/main/java/com/orange/controller/oauth/OAuthController.java#L136)、[OAuthController.java:151](../src/main/java/com/orange/controller/oauth/OAuthController.java#L151)、[OAuthController.java:174](../src/main/java/com/orange/controller/oauth/OAuthController.java#L174)<br>[AuthController.java:75](../src/main/java/com/orange/controller/user/AuthController.java#L75)<br>[UserAuthInterceptor.java:22](../src/main/java/com/orange/interceptor/UserAuthInterceptor.java#L22)、[UserAuthInterceptor.java:97](../src/main/java/com/orange/interceptor/UserAuthInterceptor.java#L97)<br>[OAuthTokenServiceImpl.java:154](../src/main/java/com/orange/service/impl/OAuthTokenServiceImpl.java#L154)、[OAuthTokenServiceImpl.java:206](../src/main/java/com/orange/service/impl/OAuthTokenServiceImpl.java#L206)<br>[OAuthTokenService.java:41](../src/main/java/com/orange/service/OAuthTokenService.java#L41) |
| `UC-Client-Id` | `/** 解析来源客户端标识，兼容旧 UC-Client-Id 请求头。 */` | [RequestUtil.java:56](../src/main/java/com/orange/common/util/RequestUtil.java#L56) |
| `UC-Client-Id` | `{@code TCL-Client-Id}（兼容 {@code UC-Client-Id}）` | [AuthController.java:77](../src/main/java/com/orange/controller/user/AuthController.java#L77)、[AuthServiceImpl.java:692](../src/main/java/com/orange/service/impl/AuthServiceImpl.java#L692) |
| `UC-Client-Id` | `throw new BusinessException(ResultCode.PARAM_ERROR, "缺少来源客户端标识（TCL-Client-Id，兼容 UC-Client-Id）");` | [AuthServiceImpl.java:704](../src/main/java/com/orange/service/impl/AuthServiceImpl.java#L704) |
| `uc_ticket` | `/** 解析跨站登录票据，兼容旧 uc_ticket 查询/表单参数。 */` | [RequestUtil.java:62](../src/main/java/com/orange/common/util/RequestUtil.java#L62) |
| `uc_ticket` | `tcl_ticket（兼容 uc_ticket）` | [OAuthController.java:114](../src/main/java/com/orange/controller/oauth/OAuthController.java#L114)、[OAuthController.java:203](../src/main/java/com/orange/controller/oauth/OAuthController.java#L203)、[OAuthTokenServiceImpl.java:141](../src/main/java/com/orange/service/impl/OAuthTokenServiceImpl.java#L141)、[OAuthTokenServiceImpl.java:264](../src/main/java/com/orange/service/impl/OAuthTokenServiceImpl.java#L264) |

## 测试中的旧名称

`uc:oauth:ticket:` 出现在 `never()` 断言中，测试要求代码不读取该旧键。

| 名称 | 原文截取 | 文件位置 |
| --- | --- | --- |
| `UC-Token` | `request.addHeader("UC-Token", "old-token");` | [RequestUtilTest.java:39](../src/test/java/com/orange/common/util/RequestUtilTest.java#L39) |
| `UC-Token` | `mockMvc.perform(get(PATH).header("UC-Token", LEGACY_PAT)` | [PatEfPlayerDataMvcTest.java:219](../src/test/java/com/orange/controller/pat/PatEfPlayerDataMvcTest.java#L219) |
| `UC-Token` | `@ValueSource(strings = {"TCL-Token", "UC-Token"})` | [UserAuthInterceptorTest.java:25](../src/test/java/com/orange/interceptor/UserAuthInterceptorTest.java#L25) |
| `UC-Token` | `request.addHeader("UC-Token", "second");` | [UserAuthInterceptorTest.java:48](../src/test/java/com/orange/interceptor/UserAuthInterceptorTest.java#L48) |
| `UC-Client-Id` | `@ValueSource(strings = {"TCL-Client-Id", "UC-Client-Id"})` | [AuthControllerTest.java:18](../src/test/java/com/orange/controller/user/AuthControllerTest.java#L18) |
| `UC-Client-Id` | `request.addHeader("UC-Client-Id", "second");` | [AuthControllerTest.java:42](../src/test/java/com/orange/controller/user/AuthControllerTest.java#L42) |
| `uc_ticket` | `if (legacy != null) request.addParameter("uc_ticket", legacy);` | [RequestUtilTest.java:47](../src/test/java/com/orange/common/util/RequestUtilTest.java#L47) |
| `uc_ticket` | `@ValueSource(strings = {"tcl_ticket", "uc_ticket"})` | [OAuthTokenServiceImplTest.java:158](../src/test/java/com/orange/service/impl/OAuthTokenServiceImplTest.java#L158) |
| `uc:oauth:ticket:` | `verify(valueOperations, never()).get("uc:oauth:ticket:incoming-ticket");` | [OAuthTokenServiceImplTest.java:173](../src/test/java/com/orange/service/impl/OAuthTokenServiceImplTest.java#L173) |
| `uc:oauth:ticket:` | `verify(valueOperations, never()).get("uc:oauth:ticket:old-ticket");` | [OAuthTokenServiceImplTest.java:187](../src/test/java/com/orange/service/impl/OAuthTokenServiceImplTest.java#L187) |
| `UC-Token`、`UC-Client-Id` | `if (legacy != null) request.addHeader("UC-" + suffix, legacy);` | [RequestUtilTest.java:52](../src/test/java/com/orange/common/util/RequestUtilTest.java#L52) |

## 文档中的历史 Redis 前缀

| 名称 | 原文截取 | 文件位置 |
| --- | --- | --- |
| `uc:oauth:access:` | `uc:oauth:access:{token}` | [docs/pat/PAT整体架构.md:105](pat/PAT整体架构.md#L105) |
| `uc:uid:oauth:`、`uc:oauth:family:` | `SREM uc:uid:oauth:{uid}`，未改写 PAT 侧或 `uc:oauth:family:*` | [docs/pat/PAT整体架构.md:346](pat/PAT整体架构.md#L346) |

## 现行 Redis 前缀 · 会话与 OAuth 凭证（9 类）

| 名称 | 原文截取 | 文件位置 |
| --- | --- | --- |
| `tcl:token:{token}` | `private static final String PREFIX_TOKEN = "tcl:token:";` | [RedisKeyUtil.java:13](../src/main/java/com/orange/common/util/RedisKeyUtil.java#L13) |
| `tcl:uid:session:{uid}` | `private static final String PREFIX_UID_SESSION = "tcl:uid:session:";` | [RedisKeyUtil.java:61](../src/main/java/com/orange/common/util/RedisKeyUtil.java#L61) |
| `tcl:oauth:access:{token}` | `private static final String PREFIX_OAUTH_ACCESS = "tcl:oauth:access:";` | [RedisKeyUtil.java:34](../src/main/java/com/orange/common/util/RedisKeyUtil.java#L34) |
| `tcl:oauth:refresh:{token}` | `private static final String PREFIX_OAUTH_REFRESH = "tcl:oauth:refresh:";` | [RedisKeyUtil.java:37](../src/main/java/com/orange/common/util/RedisKeyUtil.java#L37) |
| `tcl:uid:oauth:{uid}` | `private static final String PREFIX_UID_OAUTH = "tcl:uid:oauth:";` | [RedisKeyUtil.java:64](../src/main/java/com/orange/common/util/RedisKeyUtil.java#L64) |
| `tcl:oauth:family:{familyId}` | `private static final String PREFIX_OAUTH_FAMILY = "tcl:oauth:family:";` | [RedisKeyUtil.java:46](../src/main/java/com/orange/common/util/RedisKeyUtil.java#L46) |
| `tcl:oauth:refresh:used:{token}` | `private static final String PREFIX_OAUTH_REFRESH_USED = "tcl:oauth:refresh:used:";` | [RedisKeyUtil.java:40](../src/main/java/com/orange/common/util/RedisKeyUtil.java#L40) |
| `tcl:oauth:refresh:next:{token}` | `private static final String PREFIX_OAUTH_REFRESH_NEXT = "tcl:oauth:refresh:next:";` | [RedisKeyUtil.java:43](../src/main/java/com/orange/common/util/RedisKeyUtil.java#L43) |
| `tcl:oauth:migrate:current:{clientId}:{uid}` | `private static final String PREFIX_OAUTH_MIGRATE_CURRENT = "tcl:oauth:migrate:current:";` | [RedisKeyUtil.java:79](../src/main/java/com/orange/common/util/RedisKeyUtil.java#L79) |

## 现行 Redis 前缀 · 短期键（14 类）

| 名称 | 原文截取 | 文件位置 |
| --- | --- | --- |
| `tcl:code:{usage}:{email}` | `private static final String PREFIX_CODE = "tcl:code:";` | [RedisKeyUtil.java:16](../src/main/java/com/orange/common/util/RedisKeyUtil.java#L16) |
| `tcl:login:fail:{account}` | `private static final String PREFIX_LOGIN_FAIL = "tcl:login:fail:";` | [RedisKeyUtil.java:19](../src/main/java/com/orange/common/util/RedisKeyUtil.java#L19) |
| `tcl:lock:{account}` | `private static final String PREFIX_LOGIN_LOCK = "tcl:lock:";` | [RedisKeyUtil.java:22](../src/main/java/com/orange/common/util/RedisKeyUtil.java#L22) |
| `tcl:rate:{biz}:{target}` | `private static final String PREFIX_RATE = "tcl:rate:";` | [RedisKeyUtil.java:25](../src/main/java/com/orange/common/util/RedisKeyUtil.java#L25) |
| `tcl:oauth:code:{code}` | `private static final String PREFIX_OAUTH_CODE = "tcl:oauth:code:";` | [RedisKeyUtil.java:28](../src/main/java/com/orange/common/util/RedisKeyUtil.java#L28) |
| `tcl:oauth:code:used:{code}` | `private static final String PREFIX_OAUTH_CODE_USED = "tcl:oauth:code:used:";` | [RedisKeyUtil.java:31](../src/main/java/com/orange/common/util/RedisKeyUtil.java#L31) |
| `tcl:oauth:ticket:{ticket}` | `private static final String PREFIX_OAUTH_TICKET = "tcl:oauth:ticket:";` | [RedisKeyUtil.java:49](../src/main/java/com/orange/common/util/RedisKeyUtil.java#L49) |
| `tcl:oauth:ticket:used:{ticket}` | `private static final String PREFIX_OAUTH_TICKET_USED = "tcl:oauth:ticket:used:";` | [RedisKeyUtil.java:52](../src/main/java/com/orange/common/util/RedisKeyUtil.java#L52) |
| `tcl:oauth:consent:{pendingId}` | `private static final String PREFIX_OAUTH_CONSENT = "tcl:oauth:consent:";` | [RedisKeyUtil.java:55](../src/main/java/com/orange/common/util/RedisKeyUtil.java#L55) |
| `tcl:oauth:consent:used:{pendingId}` | `private static final String PREFIX_OAUTH_CONSENT_USED = "tcl:oauth:consent:used:";` | [RedisKeyUtil.java:58](../src/main/java/com/orange/common/util/RedisKeyUtil.java#L58) |
| `tcl:oauth:direct:channel:{channel}` | `private static final String PREFIX_DIRECT_CHANNEL = "tcl:oauth:direct:channel:";` | [RedisKeyUtil.java:67](../src/main/java/com/orange/common/util/RedisKeyUtil.java#L67) |
| `tcl:oauth:direct:ticket:{ticket}` | `private static final String PREFIX_DIRECT_TICKET = "tcl:oauth:direct:ticket:";` | [RedisKeyUtil.java:70](../src/main/java/com/orange/common/util/RedisKeyUtil.java#L70) |
| `tcl:oauth:direct:used:{ticket}` | `private static final String PREFIX_DIRECT_USED = "tcl:oauth:direct:used:";` | [RedisKeyUtil.java:73](../src/main/java/com/orange/common/util/RedisKeyUtil.java#L73) |
| `tcl:oauth:migrate:nonce:{nonce}` | `private static final String PREFIX_OAUTH_MIGRATE_NONCE = "tcl:oauth:migrate:nonce:";` | [RedisKeyUtil.java:76](../src/main/java/com/orange/common/util/RedisKeyUtil.java#L76) |
