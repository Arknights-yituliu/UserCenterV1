package com.orange.common.util;

import com.orange.common.enums.AkAccountSource;
import com.orange.common.enums.OAuthScope;
import com.orange.entity.dto.pat.PatPayload;
import org.springframework.util.StringUtils;

/** PAT 档案标识。签发判重、删除和迁移预演共用同一匹配规则。 */
public record PatGameTarget(String gameCode, String gameUid, String qualifier) {
    public static final String AK = "Arknights";
    public static final String EF = "Arknights:Endfield";

    public static boolean isSupported(String code) {
        return AK.equals(code) || EF.equals(code);
    }

    /** 无标识的历史通用 PAT 延续原有的默认取数行为。 */
    public static boolean usesPayload(PatPayload payload, String gameCode) {
        return payload != null && (payload.getGameCode() == null || gameCode.equals(payload.getGameCode()));
    }

    public static PatGameTarget endfield(String roleId, String serverId) {
        return new PatGameTarget(EF, roleId.trim(), serverId == null ? "" : serverId.trim());
    }

    /** 仅单项游戏读或写权限且带有效档案时参与判重。 */
    public static PatGameTarget from(String scope, PatPayload payload) {
        if (payload == null || !StringUtils.hasText(payload.getGameUid())
                || (!OAuthScope.GAMA_DATA_READ.getCode().equals(scope)
                && !OAuthScope.GAMA_DATA_WRITE.getCode().equals(scope))) {
            return null;
        }
        if (AK.equals(payload.getGameCode())) {
            AkAccountSource source = AkAccountSource.SKLAND.matches(payload.getSource())
                    ? AkAccountSource.SKLAND : AkAccountSource.CUSTOM;
            return new PatGameTarget(AK, payload.getGameUid().trim(), source.getValue());
        }
        return EF.equals(payload.getGameCode()) ? endfield(payload.getGameUid(), payload.getServerId()) : null;
    }
}
