package com.orange.mapper.ak;

import com.orange.entity.po.AkAccountBindingExternal;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface AkAccountBindingExternalMapper {

    @Select("SELECT id, subaccount_uid AS profileUid, origin, create_time AS createTime, update_time AS updateTime "
            + "FROM ak_account_binding_external WHERE owner_uid = #{uid} ORDER BY update_time DESC, id DESC")
    List<AkAccountBindingExternal> listByOwner(@Param("uid") Long uid);

    @Insert("INSERT INTO ak_account_binding_external (owner_uid, subaccount_uid, origin) VALUES (#{uid}, #{profileUid}, #{origin})")
    int create(@Param("uid") Long uid, @Param("profileUid") String profileUid, @Param("origin") String origin);

    String FIND_ID = "SELECT id FROM ak_account_binding_external WHERE owner_uid = #{uid} AND subaccount_uid = #{profileUid}";

    @Select(FIND_ID)
    Long findId(@Param("uid") Long uid, @Param("profileUid") String profileUid);

    @Select(FIND_ID + " FOR UPDATE")
    Long lockId(@Param("uid") Long uid, @Param("profileUid") String profileUid);

    @Update("UPDATE ak_account_binding_external SET update_time = CURRENT_TIMESTAMP(3) WHERE id = #{id}")
    void touch(long id);

    @Delete("DELETE FROM ak_account_binding_external WHERE id = #{id}")
    void delete(long id);
}
