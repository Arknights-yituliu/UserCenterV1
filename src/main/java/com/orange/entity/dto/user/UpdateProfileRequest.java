package com.orange.entity.dto.user;

import jakarta.validation.constraints.Size;

/**
 * 修改个人资料请求参数
 *
 * @author UserCenter
 */
public class UpdateProfileRequest {

    /** 注册和修改账号昵称的共同上限，按 String.length() 计。 */
    public static final int NICKNAME_MAX_LENGTH = 36;

    /** 旧客户端可能在修改头像时回传原昵称。仅变更昵称时由用户服务校验新上限。 */
    private String nickname;

    /** 头像地址 */
    @Size(max = 512, message = "头像地址长度不能超过 512")
    private String avatar;

    public String getNickname() {
        return nickname;
    }

    public void setNickname(String nickname) {
        this.nickname = nickname;
    }

    public String getAvatar() {
        return avatar;
    }

    public void setAvatar(String avatar) {
        this.avatar = avatar;
    }
}
