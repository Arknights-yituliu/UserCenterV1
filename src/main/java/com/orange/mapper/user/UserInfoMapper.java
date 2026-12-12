package com.orange.mapper.user;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.orange.entity.po.UserInfo;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 全局用户 Mapper
 *
 * @author UserCenter
 */
@Mapper
public interface UserInfoMapper extends BaseMapper<UserInfo> {

    @Select("SELECT * FROM user_info WHERE user_name = #{userName}")
    UserInfo selectByUserName(@Param("userName") String userName);

    /** 按当前账户状态和管理员授权判断，封禁或注销后残留的会话不能获得管理员权限。 */
    @Select("SELECT EXISTS (SELECT 1 FROM user_admin a JOIN user_info u ON u.uid = a.uid "
            + "WHERE a.uid = #{uid} AND a.enabled = 1 AND u.status >= 0)")
    boolean isAdmin(@Param("uid") Long uid);

    /**
     * 锁定用户行，作为同一用户跨实例创建排班表时的串行化锁。
     */
    @Select("SELECT * FROM user_info WHERE uid = #{uid} FOR UPDATE")
    UserInfo selectByUidForUpdate(@Param("uid") Long uid);
}
