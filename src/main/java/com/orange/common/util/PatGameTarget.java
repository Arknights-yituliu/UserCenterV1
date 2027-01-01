package com.orange.common.util;

import com.orange.common.enums.AkAccountSource;
import com.orange.common.enums.OAuthScope;
import com.orange.common.enums.ResultCode;
import com.orange.common.exception.BusinessException;
import com.orange.entity.dto.pat.PatPayload;
import org.springframework.util.StringUtils;

/** PAT 档案标识。用于授权和历史数据匹配。 */
public record PatGameTarget(String gameCode, String gameUid, String qualifier) {
    public static final String AK = "Arknights";
    public static final String EF = "Arknights:Endfield";

    public static boolean isSupported(String code) {
        return AK.equals(code) || EF.equals(code);
    }

    public static boolean hasGameScope(String scope) {
        return scope != null && java.util.Arrays.stream(scope.split(",")).map(String::trim)
                .anyMatch(code -> OAuthScope.GAMA_DATA_READ.getCode().equals(code)
                        || OAuthScope.GAMA_DATA_WRITE.getCode().equals(code)
                        || OAuthScope.ALL.getCode().equals(code));
    }

    /** 只有未设置任何定位字段时，才允许读取当前游戏的最新档案。 */
    public static boolean unassigned(PatPayload payload) {
        return payload == null || ((payload.getGameCode() == null || isSupported(payload.getGameCode()))
                && payload.getGameUid() == null && payload.getSource() == null && payload.getServerId() == null);
    }

    /** 返回固定授权目标。仅在允许按当前游戏选取最新档案时返回 null。 */
    public static PatGameTarget forRead(PatPayload payload, String game) {
        if (!unassigned(payload)) return require(payload, game);
        if (payload != null && payload.getGameCode() != null && !game.equals(payload.getGameCode())) {
            throw new BusinessException(ResultCode.PAT_PROFILE_DENIED);
        }
        return null;
    }

    public void checkRequest(String uid, String sourceOrServer) {
        if (uid != null || sourceOrServer != null) requireMatch(uid, sourceOrServer);
    }

    /** 写入和固定档案读取必须具备完整授权。 */
    public static PatGameTarget require(PatPayload payload, String game) {
        if (!complete(payload) || !game.equals(payload.getGameCode())) {
            throw new BusinessException(ResultCode.PAT_PROFILE_DENIED);
        }
        return new PatGameTarget(game, payload.getGameUid().trim(),
                AK.equals(game) ? payload.getSource() : payload.getServerId().trim());
    }

    public boolean matches(String uid, String sourceOrServer) {
        return gameUid.equals(uid) && qualifier.equals(sourceOrServer);
    }

    public void requireMatch(String uid, String sourceOrServer) {
        if (!matches(uid, sourceOrServer)) throw new BusinessException(ResultCode.PAT_PROFILE_DENIED);
    }

    public static boolean complete(PatPayload payload) {
        if (payload == null || !StringUtils.hasText(payload.getGameUid())) return false;
        return AK.equals(payload.getGameCode()) ? StringUtils.hasText(payload.getSource())
                : EF.equals(payload.getGameCode()) && StringUtils.hasText(payload.getServerId());
    }

    public static PatGameTarget endfield(String roleId, String serverId) {
        return new PatGameTarget(EF, roleId.trim(), serverId == null ? "" : serverId.trim());
    }

    /** 仅用于历史权限迁移预演，不参与读写鉴权。 */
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
