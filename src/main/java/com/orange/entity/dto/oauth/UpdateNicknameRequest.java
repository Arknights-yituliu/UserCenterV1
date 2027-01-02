package com.orange.entity.dto.oauth;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import static com.orange.entity.dto.user.UpdateProfileRequest.NICKNAME_MAX_LENGTH;

/**
 * 修改昵称请求参数（OAuth 侧）
 *
 * <p>仅用于 {@code POST /oauth2/profile/nickname}。昵称支持中文，不做字符集限制
 * （中文、英文、数字及其他字符均可提交），仅校验非空与长度上限 36 位；
 * 校验口径与用户侧修改资料保持一致，具体写库规则由 {@code UserService.updateProfile} 统一处理。</p>
 *
 * @author UserCenter
 */
public class UpdateNicknameRequest {

    /** 新昵称（支持中文，最长 36 位） */
    @NotBlank(message = "昵称不能为空")
    @Size(max = NICKNAME_MAX_LENGTH, message = "昵称长度不能超过 {max} 位")
    private String nickname;

    public String getNickname() {
        return nickname;
    }

    public void setNickname(String nickname) {
        this.nickname = nickname;
    }
}
