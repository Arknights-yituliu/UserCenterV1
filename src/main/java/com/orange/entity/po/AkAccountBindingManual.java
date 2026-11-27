package com.orange.entity.po;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;

import java.time.LocalDateTime;

/** 明日方舟个人存档实体。 */
@TableName("ak_account_binding_manual")
public class AkAccountBindingManual {

    /** 数据库自增主键 */
    @TableId(type = IdType.AUTO)
    private Long id;

    /** 所属酸橙云账号 UID */
    private Long ownerUid;

    /** 完整子账号 UID，对外称 profileUid */
    private String subaccountUid;

    /** 建档来源 */
    private String source;

    /** 存档备注，可为空 */
    private String note;

    /** 存档创建时间 */
    private LocalDateTime createTime;

    /** 存档最近一次数据变更时间 */
    private LocalDateTime updateTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getOwnerUid() {
        return ownerUid;
    }

    public void setOwnerUid(Long ownerUid) {
        this.ownerUid = ownerUid;
    }

    public String getSubaccountUid() {
        return subaccountUid;
    }

    public void setSubaccountUid(String subaccountUid) {
        this.subaccountUid = subaccountUid;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public String getNote() {
        return note;
    }

    public void setNote(String note) {
        this.note = note;
    }

    public LocalDateTime getCreateTime() {
        return createTime;
    }

    public void setCreateTime(LocalDateTime createTime) {
        this.createTime = createTime;
    }

    public LocalDateTime getUpdateTime() {
        return updateTime;
    }

    public void setUpdateTime(LocalDateTime updateTime) {
        this.updateTime = updateTime;
    }
}
