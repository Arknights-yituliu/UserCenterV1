package com.orange.mapper.ef;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.orange.entity.po.EfAccountBinding;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 终末地角色绑定关系 Mapper（ef_account_binding）
 *
 * <p>业务唯一性由 {@code uk_ef_owner (role_id, server_id, owner_uid)} 保证，
 * 首次上传时建立绑定，之后刷新本次上报的展示信息和最近导入时间。
 * 所有写入均要求 user_info 中仍存在绑定用户，防止延迟请求或后台任务重建已注销账户的绑定。</p>
 *
 * @author UserCenter
 */
@Mapper
public interface EfAccountBindingMapper extends BaseMapper<EfAccountBinding> {

    /** 首次资源导入只建立角色归属，不授予寻访或玩家档案读取权限。 */
    @Insert("""
            INSERT INTO ef_account_binding
                (role_id, server_id, owner_uid, nick_name, player_data_imported, pool_record_imported)
            SELECT #{roleId}, '1', #{uid}, COALESCE(#{name,jdbcType=VARCHAR}, ''), 0, 0
            FROM user_info WHERE uid = #{uid}
            ON DUPLICATE KEY UPDATE role_id = #{roleId}
            """)
    int ensureIncomeBinding(@Param("roleId") String roleId, @Param("uid") long uid, @Param("name") String name);

    /**
     * 建立或刷新玩家数据绑定：写入绑定关系并标记该角色已导入过玩家数据（角色详情）
     *
     * <p>角色展示信息为可选项：{@code null} 表示本次未上报，插入时落空串、更新时沿用旧值；
     * 显式传空串表示清空。
     * 它们按绑定行冗余存放，只用于角色列表展示，不参与唯一键与归属校验。</p>
     *
     * @param roleId     终末地游戏内角色 UID
     * @param serverId   服务器 ID（已归一化，非 null）
     * @param ownerUid   用户中心 UID
     * @param serverType 服务器类型，null 表示本次未上报
     * @param serverName 服务器名称，null 表示本次未上报
     * @param nickName   玩家昵称，null 表示本次未上报
     * @return 影响行数
     */
    @Insert("INSERT INTO ef_account_binding "
            + "(role_id, server_id, server_type, server_name, nick_name, owner_uid, player_data_imported) "
            + "SELECT #{roleId}, #{serverId}, "
            + "COALESCE(#{serverType,jdbcType=VARCHAR}, ''), "
            + "COALESCE(#{serverName,jdbcType=VARCHAR}, ''), "
            + "COALESCE(#{nickName,jdbcType=VARCHAR}, ''), "
            + "#{ownerUid}, 1 FROM user_info WHERE uid = #{ownerUid} "
            + "ON DUPLICATE KEY UPDATE "
            + "server_type = COALESCE(#{serverType,jdbcType=VARCHAR}, server_type), "
            + "server_name = COALESCE(#{serverName,jdbcType=VARCHAR}, server_name), "
            + "nick_name = COALESCE(#{nickName,jdbcType=VARCHAR}, nick_name), "
            + "player_data_imported = 1, update_time = NOW(3)")
    int upsertBinding(@Param("roleId") String roleId,
                      @Param("serverId") String serverId,
                      @Param("ownerUid") Long ownerUid,
                      @Param("serverType") String serverType,
                      @Param("serverName") String serverName,
                      @Param("nickName") String nickName);

    /**
     * 建立或刷新寻访记录绑定：写入角色档案并标记该角色已导入过寻访记录
     *
     * <p>使用寻访请求的服务器 ID。上游未提供服务器信息时优先沿用已有值，再用服 1 的默认值，
     * 保留玩家数据导入标记、来源和用户备注。</p>
     *
     * @param roleId   终末地游戏内角色 UID
     * @param ownerUid 用户中心 UID
     * @param serverId 寻访服务器 ID
     * @param serverType 服务器类型
     * @param serverName 服务器名称
     * @param nickName 玩家昵称
     * @return 影响行数
     */
    @Insert("INSERT INTO ef_account_binding "
            + "(role_id, server_id, owner_uid, server_type, server_name, nick_name, pool_record_imported) "
            + "SELECT #{roleId}, #{serverId}, #{ownerUid}, "
            + "COALESCE(#{serverType,jdbcType=VARCHAR}, 'domestic'), COALESCE(#{serverName,jdbcType=VARCHAR}, 'China'), "
            + "COALESCE(#{nickName,jdbcType=VARCHAR}, ''), 1 "
            + "FROM user_info WHERE uid = #{ownerUid} "
            + "ON DUPLICATE KEY UPDATE "
            + "server_type = COALESCE(#{serverType,jdbcType=VARCHAR}, NULLIF(server_type, ''), 'domestic'), "
            + "server_name = COALESCE(#{serverName,jdbcType=VARCHAR}, NULLIF(server_name, ''), 'China'), "
            + "nick_name = COALESCE(#{nickName,jdbcType=VARCHAR}, nick_name), "
            + "pool_record_imported = 1, update_time = NOW(3)")
    int upsertPoolRecordBinding(@Param("roleId") String roleId,
                                @Param("serverId") String serverId,
                                @Param("ownerUid") Long ownerUid,
                                @Param("serverType") String serverType,
                                @Param("serverName") String serverName,
                                @Param("nickName") String nickName);

    /**
     * 查询当前用户已导入过数据的终末地角色，按最近导入时间倒序
     *
     * <p>倒序是为了让前端默认展示最新导入的角色数据；同一毫秒内导入的角色再按
     * role_id、server_id 排序，保证展示顺序稳定可复现。
     * 显式排除 owner_uid = 0 的匿名导入档案，匿名历史只有在该角色被鉴权导入、
     * 建立真实归属后才会出现在列表中。</p>
     *
     * @param ownerUid 用户中心 UID
     * @return 绑定关系列表（含角色档案与最近导入时间），最近导入的在前
     */
    @Select("SELECT * FROM ef_account_binding WHERE owner_uid = #{ownerUid} AND owner_uid > 0 "
            + "ORDER BY update_time DESC, role_id ASC, server_id ASC")
    List<EfAccountBinding> selectByOwnerOrderByUpdateTime(@Param("ownerUid") Long ownerUid);

    /** PAT 取最近保存过玩家数据的有效角色，不受寻访导入时间影响。 */
    @Select("""
            SELECT b.* FROM ef_account_binding b
            INNER JOIN ef_player_data d ON d.role_id = b.role_id AND d.server_id = b.server_id
            WHERE b.owner_uid = #{ownerUid} AND b.owner_uid > 0 AND b.player_data_imported = 1
              AND TRIM(b.server_id) <> '' AND TRIM(b.role_id) <> ''
            ORDER BY d.update_time DESC, b.role_id ASC, b.server_id ASC LIMIT 1
            """)
    EfAccountBinding selectLatestPatBinding(@Param("ownerUid") Long ownerUid);

    /** 只锁定本人已有的绑定，重复保存相同备注也能区分未绑定与未发生变化。 */
    @Select("SELECT id FROM ef_account_binding WHERE role_id = #{roleId} AND server_id = #{serverId} "
            + "AND owner_uid = #{ownerUid} AND owner_uid > 0 FOR UPDATE")
    Long lockBindingId(@Param("roleId") String roleId, @Param("serverId") String serverId,
                       @Param("ownerUid") Long ownerUid);

    /** 显式保留最近导入时间，避免触发 MySQL 的 ON UPDATE CURRENT_TIMESTAMP。 */
    @Update("UPDATE ef_account_binding SET note = #{note,jdbcType=VARCHAR}, update_time = update_time WHERE id = #{id}")
    void updateNote(@Param("id") Long id, @Param("note") String note);

    /**
     * 统计当前用户已导入玩家数据的绑定
     *
     * @param roleId   终末地游戏内角色 UID
     * @param serverId 服务器 ID（已归一化，非 null）
     * @param ownerUid 用户中心 UID
     * @return 绑定条数，0 表示未绑定
     */
    @Select("SELECT COUNT(1) FROM ef_account_binding "
            + "WHERE role_id = #{roleId} AND server_id = #{serverId} AND owner_uid = #{ownerUid} "
            + "AND owner_uid > 0 AND player_data_imported = 1")
    int countBinding(@Param("roleId") String roleId,
                     @Param("serverId") String serverId,
                     @Param("ownerUid") Long ownerUid);

    /** 仅允许读取本人在指定服务器导入过的寻访记录。 */
    @Select("SELECT * FROM ef_account_binding WHERE role_id = #{roleId} AND owner_uid = #{ownerUid} "
            + "AND owner_uid > 0 AND pool_record_imported = 1 AND server_id = #{serverId}")
    EfAccountBinding selectPoolBinding(@Param("roleId") String roleId,
                                       @Param("serverId") String serverId,
                                       @Param("ownerUid") Long ownerUid);

    @Select("SELECT * FROM ef_account_binding WHERE owner_uid = #{ownerUid} AND owner_uid > 0 "
            + "AND pool_record_imported = 1 AND server_id = #{serverId} ORDER BY update_time DESC, role_id ASC")
    List<EfAccountBinding> selectPoolBindings(@Param("ownerUid") Long ownerUid,
                                              @Param("serverId") String serverId);
}
