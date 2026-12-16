package com.orange.mapper.ak;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.orange.entity.po.AkAccountBindingCustom;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface AkAccountBindingCustomMapper extends BaseMapper<AkAccountBindingCustom> {

    @Select("SELECT uid FROM user_info WHERE uid = #{uid} FOR UPDATE")
    Long lockOwner(@Param("uid") Long uid);

    @Select("SELECT * FROM ak_account_binding_custom WHERE owner_uid = #{uid} ORDER BY update_time DESC, id DESC")
    List<AkAccountBindingCustom> listByOwner(@Param("uid") Long uid);

    String PROFILE_FILTER = " FROM ak_account_binding_custom WHERE owner_uid = #{uid} AND subaccount_uid = #{subaccountUid}";
    String FIND_SOURCE = "SELECT source" + PROFILE_FILTER;

    @Select("SELECT *" + PROFILE_FILTER)
    AkAccountBindingCustom findByOwnerAndSubaccountUid(@Param("uid") Long uid,
                                                      @Param("subaccountUid") String subaccountUid);

    @Select(FIND_SOURCE)
    String findSource(@Param("uid") Long uid, @Param("subaccountUid") String subaccountUid);

    @Select(FIND_SOURCE + " FOR UPDATE")
    String lockSource(@Param("uid") Long uid, @Param("subaccountUid") String subaccountUid);

    @Select("SELECT id" + PROFILE_FILTER + " FOR UPDATE")
    Long lockId(@Param("uid") Long uid, @Param("subaccountUid") String subaccountUid);

    @Update("UPDATE ak_account_binding_custom SET note = #{note,jdbcType=VARCHAR} "
            + "WHERE owner_uid = #{uid} AND subaccount_uid = #{subaccountUid}")
    void updateNote(@Param("uid") Long uid, @Param("subaccountUid") String subaccountUid, @Param("note") String note);

    @Update("UPDATE ak_account_binding_custom SET update_time = CURRENT_TIMESTAMP(3) WHERE id = #{id}")
    void touch(long id);
}
