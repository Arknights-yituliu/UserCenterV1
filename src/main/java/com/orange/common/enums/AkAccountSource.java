package com.orange.common.enums;

import com.orange.common.exception.BusinessException;

/** 明日方舟账号的取数来源。 */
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

    public static AkAccountSource fromValue(String value) {
        for (AkAccountSource source : values()) {
            if (source.matches(value)) {
                return source;
            }
        }
        throw new BusinessException(ResultCode.PARAM_VALID_ERROR, "source 仅支持 custom 或 skland");
    }
}
