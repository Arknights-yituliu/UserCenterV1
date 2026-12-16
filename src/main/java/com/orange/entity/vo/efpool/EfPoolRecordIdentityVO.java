package com.orange.entity.vo.efpool;

/**
 * 寻访记录导入任务完成后返回的角色身份信息
 *
 * @author UserCenter
 */
public class EfPoolRecordIdentityVO {

    /** 终末地游戏内角色 UID */
    private String roleId;

    /** 玩家昵称 */
    private String nickName;

    public EfPoolRecordIdentityVO() {
    }

    public EfPoolRecordIdentityVO(String roleId, String nickName) {
        this.roleId = roleId;
        this.nickName = nickName;
    }

    public String getRoleId() {
        return roleId;
    }

    public void setRoleId(String roleId) {
        this.roleId = roleId;
    }

    public String getNickName() {
        return nickName;
    }

    public void setNickName(String nickName) {
        this.nickName = nickName;
    }
}
