package com.orange.entity.po;

import com.baomidou.mybatisplus.annotation.TableName;

/**
 * 个人存档干员明细，每个存档按干员编码去重。
 *
 * <p>所有数值属性非空，缺省/null/空字符串在保存前统一归一化为 0（owned 个人存档缺省归一化为 0）。</p>
 *
 * @author UserCenter
 */
@TableName("ak_operator_state_custom")
public class AkOperatorStateCustom extends AkOperatorProgress {

    /** 子账号 UID */
    private String subaccountUid;

    public String getSubaccountUid() {
        return subaccountUid;
    }

    public void setSubaccountUid(String subaccountUid) {
        this.subaccountUid = subaccountUid;
    }
}
