package com.orange.service.impl;

import com.orange.common.enums.AkAccountSource;
import com.orange.common.enums.ResultCode;
import com.orange.common.exception.BusinessException;

import java.util.regex.Pattern;

final class AkSubaccountUid {

    private static final Pattern NUMERIC_SUFFIX = Pattern.compile("[0-9]");

    private AkSubaccountUid() {}

    static void validateForCreation(Long uid, String value) {
        validate(uid, value);
        String suffix = value.substring(value.indexOf('_') + 1);
        if (!NUMERIC_SUFFIX.matcher(suffix).matches()) {
            throw new BusinessException(ResultCode.PARAM_VALID_ERROR, "subaccountUid 后缀须为一位半角数字（0 至 9）");
        }
    }

    /** 校验所属账号及 UID 格式，以便按原 UID 访问已有存档。 */
    static void validate(Long uid, String value) {
        int split = value == null ? -1 : value.indexOf('_');
        if (split < 1 || value.lastIndexOf('_') != split || split + 1 == value.length()
                || value.codePointCount(0, value.length()) > 32) {
            throw invalid();
        }
        if (!value.substring(0, split).equals(uid.toString())) {
            throw new BusinessException(ResultCode.FORBIDDEN, "不能访问其他酸橙云账号的存档");
        }
        String suffix = value.substring(split + 1);
        if (isSpace(suffix.codePointAt(0)) || isSpace(suffix.codePointBefore(suffix.length()))
                || suffix.codePoints().anyMatch(AkSubaccountUid::invalidCharacter)) {
            throw invalid();
        }
    }

    private static boolean isSpace(int cp) {
        return Character.isSpaceChar(cp) || Character.isWhitespace(cp);
    }

    private static boolean invalidCharacter(int cp) {
        return switch (Character.getType(cp)) {
            case Character.CONTROL, Character.FORMAT, Character.SURROGATE, Character.UNASSIGNED,
                 Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> true;
            default -> false;
        };
    }

    static <T> T requireExisting(T value) {
        if (value == null) {
            throw new BusinessException(ResultCode.PARAM_VALID_ERROR, "个人存档不存在");
        }
        return value;
    }

    static void requireMatchingSource(String requestedSource, String storedSource) {
        String profileSource = AkAccountSource.customProfileSource(requireExisting(storedSource));
        if (requestedSource != null && !requestedSource.equals(profileSource)) {
            throw new BusinessException(ResultCode.PARAM_VALID_ERROR, "source 与个人存档来源不一致");
        }
    }

    private static BusinessException invalid() {
        return new BusinessException(ResultCode.PARAM_VALID_ERROR, "subaccountUid 须为当前账号UID_自填后缀，最长32个字符");
    }
}
