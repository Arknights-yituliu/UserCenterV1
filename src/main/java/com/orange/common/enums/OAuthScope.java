package com.orange.common.enums;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * 平台支持的 OAuth 授权范围。
 *
 * <p>该枚举是 scope 标识、前端展示文案和敏感级别的唯一来源。客户端注册时只能
 * 选择这里声明的范围；客户端申请时校验登记范围，用户可在确认页调整授权。</p>
 *
 * <p>{@link #ALL} 是元范围（通配符）：它被标记为 {@code manualOnly}，不会出现在注册 /
 * 编辑可选项也不出现在 scope 元数据接口里，只能由管理员直接写库授予，且仅对机密客户端生效。</p>
 *
 * <p>游戏读写权限各自覆盖全部游戏，读和写相互独立。</p>
 *
 * @author UserCenter
 */
public enum OAuthScope {

    /** 读取用户基础资料。 */
    USER_READ("user.read", "基础资料", "读取你的用户 ID、昵称和头像", false, false),

    /** 读取并修改用户个人资料。 */
    USER_PROFILE("user.profile", "个人资料", "读取并修改你的个人资料", true, false),

    /** 读取当前客户端名下的用户配置，以及用户自己的排班表。 */
    CONFIG_READ("config.read", "读取应用配置", "读取该应用名下的用户配置，以及查看你的排班表", false, false),

    /** 写入或删除当前客户端名下的用户配置，以及保存或删除用户排班表。 */
    CONFIG_WRITE("config.write", "管理应用配置", "创建、修改或删除该应用名下的用户配置，以及保存或删除你的排班表", false, false),

    /** 读取用户游戏数据。 */
    GAMA_DATA_READ("gama-data.read", "读取游戏数据", "读取你在所有游戏中的数据", true, false),

    /** 写入用户游戏数据。 */
    GAMA_DATA_WRITE("gama-data.write", "写入游戏数据", "保存或删除你在所有游戏中的数据", true, false),

    /** 全部授权范围（通配符），仅允许管理员手工写库授予。 */
    ALL("all", "全部权限", "访问平台全部接口（仅限管理员手工授予）", true, true);

    private static final Map<String, OAuthScope> BY_CODE = Arrays.stream(values())
            .collect(Collectors.toUnmodifiableMap(OAuthScope::getCode, scope -> scope));
    private static final List<OAuthScope> SELECTABLE = Arrays.stream(values())
            .filter(scope -> !scope.manualOnly)
            .toList();

    private final String code;
    private final String name;
    private final String description;
    private final boolean sensitive;
    private final boolean manualOnly;

    OAuthScope(String code, String name, String description, boolean sensitive, boolean manualOnly) {
        this.code = code;
        this.name = name;
        this.description = description;
        this.sensitive = sensitive;
        this.manualOnly = manualOnly;
    }

    public String getCode() {
        return code;
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    public boolean isSensitive() {
        return sensitive;
    }

    /**
     * 是否仅允许管理员手工写库配置。
     *
     * @return true 表示不允许通过注册 / 编辑接口提交
     */
    public boolean isManualOnly() {
        return manualOnly;
    }

    /** 已授权标识须精确匹配，只有 all 可以通配。 */
    public static boolean covers(String grantedCode, OAuthScope required) {
        return required != null && (ALL.code.equals(grantedCode) || required.code.equals(grantedCode));
    }

    /**
     * 依据协议标识查找 scope；匹配严格区分大小写且不自动去除空白。
     *
     * @param code scope 标识
     * @return 对应范围；未知值返回空
     */
    public static Optional<OAuthScope> findByCode(String code) {
        return code == null ? Optional.empty() : Optional.ofNullable(BY_CODE.get(code));
    }

    /**
     * 返回可由非管理员选择的授权范围（排除仅限管理员手工写库授予的元范围）。
     *
     * <p>用于客户端注册 / 编辑的可选项，以及用户在确认页 / 授权管理页可追加的范围；
     * 元范围 {@link #ALL} 不属于此列，只能由管理员直接写库授予。</p>
     *
     * @return 可选项列表，顺序与枚举声明一致
     */
    public static List<OAuthScope> selectable() {
        return new ArrayList<>(SELECTABLE);
    }
}
