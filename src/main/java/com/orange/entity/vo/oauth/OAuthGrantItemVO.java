package com.orange.entity.vo.oauth;

import java.time.LocalDateTime;

/**
 * 授权条目视图对象（按 client 分组后，组内某一次授权的具体信息）
 *
 * @author UserCenter
 */
public class OAuthGrantItemVO {

    /** 授权范围（逗号分隔） */
    private String scope;

    /** 首次授权时间，缺少签发记录的历史授权返回 null。 */
    private LocalDateTime createdAt;

    /** 剩余有效期（秒，>0） */
    private Long expiresInSeconds;

    /** 当前客户端是否可以用该授权刷新访问令牌。 */
    private boolean refreshable;

    /** 刷新令牌剩余秒数，无有效刷新令牌时为空。 */
    private Long refreshExpiresInSeconds;

    public boolean isRefreshable() {
        return refreshable;
    }

    public void setRefreshable(boolean refreshable) {
        this.refreshable = refreshable;
    }

    public Long getRefreshExpiresInSeconds() {
        return refreshExpiresInSeconds;
    }

    public void setRefreshExpiresInSeconds(Long refreshExpiresInSeconds) {
        this.refreshExpiresInSeconds = refreshExpiresInSeconds;
    }

    public String getScope() {
        return scope;
    }

    public void setScope(String scope) {
        this.scope = scope;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    public Long getExpiresInSeconds() {
        return expiresInSeconds;
    }

    public void setExpiresInSeconds(Long expiresInSeconds) {
        this.expiresInSeconds = expiresInSeconds;
    }
}
