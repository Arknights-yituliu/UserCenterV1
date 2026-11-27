package com.orange.service.impl;

import com.orange.common.enums.ResultCode;
import com.orange.common.exception.BusinessException;

final class AkProfileUid {

    private AkProfileUid() {}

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
                || suffix.codePoints().anyMatch(AkProfileUid::invalidCharacter)) {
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

    static long requireExisting(Long profileId) {
        if (profileId == null) {
            throw new BusinessException(ResultCode.PARAM_VALID_ERROR, "个人存档不存在");
        }
        return profileId;
    }

    private static BusinessException invalid() {
        return new BusinessException(ResultCode.PARAM_VALID_ERROR, "profileUid 须为当前账号UID_自填后缀，最长32个字符");
    }
}
