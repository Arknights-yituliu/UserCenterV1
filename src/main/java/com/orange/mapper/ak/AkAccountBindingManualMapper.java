package com.orange.mapper.ak;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.orange.entity.po.AkAccountBindingManual;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface AkAccountBindingManualMapper extends BaseMapper<AkAccountBindingManual> {

    @Select("SELECT * FROM ak_account_binding_manual WHERE owner_uid = #{uid} ORDER BY update_time DESC, id DESC")
    List<AkAccountBindingManual> listByOwner(@Param("uid") Long uid);

    String FIND_ID = "SELECT id FROM ak_account_binding_manual WHERE owner_uid = #{uid} AND subaccount_uid = #{subaccountUid}";

    @Select(FIND_ID)
    Long findId(@Param("uid") Long uid, @Param("subaccountUid") String subaccountUid);

    @Select(FIND_ID + " FOR UPDATE")
    Long lockId(@Param("uid") Long uid, @Param("subaccountUid") String subaccountUid);

    @Update("UPDATE ak_account_binding_manual SET update_time = CURRENT_TIMESTAMP(3) WHERE id = #{id}")
    void touch(long id);
}
