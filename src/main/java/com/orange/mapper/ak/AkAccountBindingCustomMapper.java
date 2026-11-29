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

    @Select("SELECT * FROM ak_account_binding_custom WHERE owner_uid = #{uid} ORDER BY update_time DESC, id DESC")
    List<AkAccountBindingCustom> listByOwner(@Param("uid") Long uid);

    String PROFILE_FILTER = " FROM ak_account_binding_custom WHERE owner_uid = #{uid} AND subaccount_uid = #{subaccountUid}";
    String FIND_ID = "SELECT id" + PROFILE_FILTER;

    @Select("SELECT *" + PROFILE_FILTER)
    AkAccountBindingCustom findByOwnerAndSubaccountUid(@Param("uid") Long uid,
                                                      @Param("subaccountUid") String subaccountUid);

    @Select(FIND_ID)
    Long findId(@Param("uid") Long uid, @Param("subaccountUid") String subaccountUid);

    @Select(FIND_ID + " FOR UPDATE")
    Long lockId(@Param("uid") Long uid, @Param("subaccountUid") String subaccountUid);

    @Update("UPDATE ak_account_binding_custom SET update_time = CURRENT_TIMESTAMP(3) WHERE id = #{id}")
    void touch(long id);
}
