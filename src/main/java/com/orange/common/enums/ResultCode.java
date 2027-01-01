package com.orange.common.enums;

/**
 * 业务错误码枚举
 *
 * <p>分段约定（见设计方案）：200=成功，1xxxx=参数错误，2xxxx=账号错误，
 * 3xxxx=验证码/限流，4xxxx=系统内部，8xxxx=认证/权限/签名</p>
 *
 * @author UserCenter
 */
public enum ResultCode {

    /** 操作成功 */
    SUCCESS(200, "操作成功"),

    // ---------- 1xxxx 参数/格式错误 ----------
    /** 参数错误 */
    PARAM_ERROR(10001, "参数错误"),
    /** 参数校验失败 */
    PARAM_VALID_ERROR(10002, "参数校验失败"),
    /** 非法操作 */
    ILLEGAL_OPERATION(10003, "非法操作"),
    /** 配置存储总量超过大小限制 */
    CONFIG_TOO_LARGE(10004, "配置存储总量超过大小限制（500KB）"),
    /** 用户配置内容版本冲突 */
    CONFIG_HASH_CONFLICT(10005, "配置已被更新"),
    // ---------- 2xxxx 账号错误 ----------
    /** 用户不存在 */
    USER_NOT_FOUND(20001, "用户不存在"),
    /** 密码登录时不区分账号不存在和密码不匹配 */
    PASSWORD_ERROR(20002, "账号或密码错误"),
    /** 邮箱已被注册 */
    EMAIL_ALREADY_EXISTS(20003, "该邮箱已被注册"),
    /** 账号被封禁 */
    USER_BANNED(20004, "账号已被封禁"),
    /** 账号名称为空 */
    USERNAME_EMPTY(20005, "账号不能为空"),
    /** 账号未绑定邮箱 */
    EMAIL_NOT_BOUND(20006, "该账号未绑定邮箱"),
    /** 用户名已被注册 */
    USERNAME_ALREADY_EXISTS(20007, "该用户名已被注册"),

    // ---------- 3xxxx 验证码/限流 ----------
    /** 验证码错误 */
    CODE_ERROR(30001, "验证码错误"),
    /** 验证码过期 */
    CODE_EXPIRED(30002, "验证码已过期，请重新获取"),
    /** 验证码发送太频繁 */
    CODE_SEND_TOO_FREQUENT(30003, "验证码发送过于频繁，请稍后再试"),
    /** 登录失败次数过多被锁定 */
    LOGIN_LOCKED(30004, "登录失败次数过多，账号已临时锁定"),
    /** IP 限流 */
    IP_RATE_LIMITED(30005, "请求过于频繁，请稍后再试"),
    /** 同一游戏账号的干员上传限流 */
    AK_UPLOAD_RATE_LIMITED(30006, "该游戏账号上传过于频繁，请稍后再试"),
    /** 同一个人存档的建档请求限流 */
    AK_PROFILE_CREATE_RATE_LIMITED(30007, "该存档创建过于频繁，请稍后再试"),
    /** 明日方舟与终末地共享的上传并发已满 */
    GAME_UPLOAD_BUSY(30008, "游戏数据上传繁忙，请稍后重试"),

    // ---------- 4xxxx 系统内部错误 ----------
    /** 系统内部错误 */
    SYSTEM_ERROR(40001, "系统繁忙，请稍后再试"),
    /** 邮件发送失败 */
    MAIL_SEND_FAILED(40002, "验证码发送失败，请稍后再试"),
    /** 共享限流设施不可用 */
    RATE_LIMITER_UNAVAILABLE(40003, "限流服务不可用，请稍后再试"),
    /** 数据写入冲突且重试次数耗尽（可重试） */
    OPERATOR_SAVE_CONFLICT(40004, "干员数据保存冲突，请重试"),
    /** 第三方接口（森空岛 / 鹰角通行证）调用失败 */
    OUTER_API_INVOKE_ERROR(40005, "第三方接口调用失败，请稍后再试"),

    // ---------- 8xxxx 认证/权限/签名错误 ----------
    /** 未登录或 token 无效 */
    NOT_LOGIN(80001, "未登录或登录已失效"),
    /** token 已过期 */
    TOKEN_EXPIRED(80002, "登录已过期，请重新登录"),
    /** 无权限操作 */
    FORBIDDEN(80008, "无权限操作"),

    // ---------- 9xxxx OAuth2 授权错误 ----------
    /** OAuth 客户端不存在或已停用 */
    OAUTH_CLIENT_INVALID(90001, "OAuth 客户端不存在或已停用"),
    /** 回调地址不在白名单内 */
    OAUTH_REDIRECT_URI_INVALID(90002, "回调地址不在白名单内"),
    /** 请求的权限范围未授权 */
    OAUTH_SCOPE_INVALID(90003, "请求的权限范围未授权"),
    /** 授权码无效或已过期 */
    OAUTH_CODE_INVALID(90004, "授权码无效或已过期"),
    /** 授权码已被使用 */
    OAUTH_CODE_REUSED(90005, "授权码已被使用"),
    /** 授权类型不支持 */
    OAUTH_GRANT_INVALID(90006, "授权类型不支持"),
    /** 客户端密钥校验失败 */
    OAUTH_SECRET_INVALID(90007, "客户端密钥校验失败"),
    /** PKCE 校验失败 */
    OAUTH_PKCE_INVALID(90008, "PKCE 校验失败"),
    /** OAuth 令牌无效、已过期或一次性令牌已被使用 */
    OAUTH_TOKEN_INVALID(90009, "OAuth 令牌无效、已过期或已被使用"),
    /** 跨站登录票据无效或已过期 */
    OAUTH_TICKET_INVALID(90010, "登录票据无效或已过期"),
    /** 授权确认单无效或已过期 */
    OAUTH_CONSENT_INVALID(90011, "授权确认单无效或已过期，请重新发起授权"),
    /** 客户端数量已达上限 */
    OAUTH_CLIENT_LIMIT(90012, "客户端数量已达上限"),
    /** 客户端待管理员审批或已被封禁 */
    OAUTH_CLIENT_BANNED(90013, "OAuth 客户端待管理员审批或已被封禁"),
    /** 客户端未开通直连认证能力 */
    OAUTH_DIRECT_AUTH_NOT_ALLOWED(90014, "OAuth 客户端未开通直连认证能力"),
    /** 迁移兑换接口未开启 */
    OAUTH_MIGRATE_DISABLED(90015, "迁移兑换接口未开启"),
    /** 迁移请求签名校验失败 */
    OAUTH_MIGRATE_SIGN_INVALID(90016, "迁移请求签名校验失败"),
    /** 迁移请求已过期或已被使用 */
    OAUTH_MIGRATE_REPLAY(90017, "迁移请求已过期或已被使用"),

    PAT_GAME_DUPLICATE(90018, "该档案已有相同权限的有效令牌，请查看或重置已有令牌"),
    PAT_RESET_INVALID(90019, "令牌不存在、已失效或已重置，请刷新列表"),
    PAT_PROFILE_DENIED(90020, "该 Token 无权访问此档案");

    /** 状态码 */
    private final int code;

    /** 默认消息 */
    private final String message;

    ResultCode(int code, String message) {
        this.code = code;
        this.message = message;
    }

    public int getCode() {
        return code;
    }

    public String getMessage() {
        return message;
    }
}
