package com.orange.entity.dto.akoperator;

import jakarta.validation.constraints.NotBlank;

/**
 * 设置默认数据来源请求参数
 *
 * <p>请求使用账号列表返回的 {@code akUid} 和 {@code source}。服务层校验目标的来源和归属。</p>
 *
 * @author UserCenter
 */
public class AkDefaultSourceRequest {

    /** 数据条目的归属键：森空岛为游戏账号 UID，个人存档为完整存档 UID */
    @NotBlank(message = "游戏账号UID不能为空")
    private String akUid;

    /** 账号列表返回的来源：skland 或个人存档的建档来源 */
    @NotBlank(message = "数据来源不能为空")
    private String source;

    /**
     * 获取数据条目的归属键
     *
     * @return 游戏账号 UID 或完整存档 UID
     */
    public String getAkUid() {
        return akUid;
    }

    /**
     * 设置数据条目的归属键
     *
     * @param akUid 游戏账号 UID 或完整存档 UID
     */
    public void setAkUid(String akUid) {
        this.akUid = akUid;
    }

    /**
     * 获取数据来源
     *
     * @return 账号列表返回的来源
     */
    public String getSource() {
        return source;
    }

    /**
     * 设置数据来源
     *
     * @param source 账号列表返回的来源
     */
    public void setSource(String source) {
        this.source = source;
    }
}
