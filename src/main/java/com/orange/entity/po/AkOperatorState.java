package com.orange.entity.po;

import com.baomidou.mybatisplus.annotation.TableName;

/**
 * 干员养成状态实体（ak_operator_state）：一行一个干员，按 ak_uid 归属
 *
 * <p>记录某游戏账号下每个干员的当前养成状态（是否持有、等级、精英化、技能、模组、潜能）。
 * 所有数值属性非空，缺省/null/空字符串在保存前统一归一化为 0（owned 缺省归一化为 1）。</p>
 *
 * @author UserCenter
 */
@TableName("ak_operator_state")
public class AkOperatorState extends AkOperatorProgress {

    /** 游戏账号 UID，数据归属键 */
    private String akUid;

    public String getAkUid() {
        return akUid;
    }

    public void setAkUid(String akUid) {
        this.akUid = akUid;
    }
}
