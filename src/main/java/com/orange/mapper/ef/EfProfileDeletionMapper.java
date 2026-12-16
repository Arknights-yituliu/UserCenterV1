package com.orange.mapper.ef;

import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 档案删除专用。锁定同服角色的绑定范围后才能判断是否可以清除共享正文。 */
@Mapper
public interface EfProfileDeletionMapper {

    @Select("SELECT owner_uid FROM ef_account_binding WHERE role_id = #{roleId} AND server_id = #{serverId} "
            + "AND owner_uid > 0 ORDER BY owner_uid FOR UPDATE")
    List<Long> lockOwners(@Param("roleId") String roleId, @Param("serverId") String serverId);

    @Delete("DELETE FROM ef_account_binding WHERE owner_uid = #{uid} AND role_id = #{roleId} AND server_id = #{serverId}")
    int deleteBinding(@Param("uid") Long uid, @Param("roleId") String roleId, @Param("serverId") String serverId);

    @Delete("DELETE FROM ef_player_pool_record_task WHERE owner_uid = #{uid} AND role_id = #{roleId} AND complete_flag = 1")
    int deleteCompletedTasks(@Param("uid") Long uid, @Param("roleId") String roleId);

    @Delete("DELETE FROM ef_player_data WHERE role_id = #{roleId} AND server_id = #{serverId}")
    int deletePlayerData(@Param("roleId") String roleId, @Param("serverId") String serverId);

    @Delete("DELETE FROM ef_character_pool_record WHERE role_id = #{roleId} AND server_id = #{serverId}")
    int deleteCharacters(@Param("roleId") String roleId, @Param("serverId") String serverId);

    @Delete("DELETE FROM ef_weapon_pool_record WHERE role_id = #{roleId} AND server_id = #{serverId}")
    int deleteWeapons(@Param("roleId") String roleId, @Param("serverId") String serverId);
}
