package com.orange.entity.dto.akoperator;

/** 干员上传时携带的个人存档信息。 */
public class AkSubaccountInfoRequest {

    /** 完整的个人存档 UID。 */
    private String subaccountUid;

    public String getSubaccountUid() {
        return subaccountUid;
    }

    public void setSubaccountUid(String subaccountUid) {
        this.subaccountUid = subaccountUid;
    }
}
