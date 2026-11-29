package com.orange.common.enums;

/** 明日方舟账号的存储类型。 */
public enum AkAccountSource {

    SKLAND("skland"),
    CUSTOM("custom");

    private final String value;

    AkAccountSource(String value) {
        this.value = value;
    }

    public String getValue() {
        return value;
    }

    public boolean matches(String candidate) {
        return value.equals(candidate);
    }

    /** 历史存档可能用了保留值 skland，对外按 custom 读取。 */
    public static String customProfileSource(String storedSource) {
        return SKLAND.matches(storedSource) ? CUSTOM.getValue() : storedSource;
    }
}
