package com.orange.entity.vo;

import java.time.LocalDateTime;

/**
 * 会话列表项视图对象
 *
 * @author UserCenter
 */
public class SessionVO {

    /** 本人管理会话用的标识，不是登录凭证。 */
    private String sessionId;
    private boolean current;

    /** 来源客户端 id */
    private String clientId;

    /** 登录时间 */
    private LocalDateTime loginTime;

    public String getSessionId() {
        return sessionId;
    }

    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }

    public boolean isCurrent() {
        return current;
    }

    public void setCurrent(boolean current) {
        this.current = current;
    }

    public String getClientId() {
        return clientId;
    }

    public void setClientId(String clientId) {
        this.clientId = clientId;
    }

    public LocalDateTime getLoginTime() {
        return loginTime;
    }

    public void setLoginTime(LocalDateTime loginTime) {
        this.loginTime = loginTime;
    }
}
