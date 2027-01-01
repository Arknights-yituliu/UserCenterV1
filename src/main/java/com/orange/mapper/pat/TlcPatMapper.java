package com.orange.mapper.pat;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.orange.entity.po.TlcPat;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

/**
 * 个人访问令牌 Mapper（tlc_pat）
 *
 * @author UserCenter
 */
@Mapper
public interface TlcPatMapper extends BaseMapper<TlcPat> {

    /** 首次签发尚无 PAT 行可锁，锁定所属用户以串行化同一用户的游戏令牌签发和重置。 */
    @Select("SELECT uid FROM user_info WHERE uid = #{uid} FOR UPDATE")
    Long lockOwner(@Param("uid") Long uid);

    /** 档案事务仅按原记录 ID 核验令牌仍有效，无需读取明文。 */
    @Select("SELECT id FROM tlc_pat WHERE uid = #{uid} AND id = #{id} AND expire_time > CURRENT_TIMESTAMP FOR UPDATE")
    Long lockActive(@Param("uid") Long uid, @Param("id") Long id);

    /** 并发请求可能同时读到旧时间，更新时复核记录、有效期和上次验证时间。 */
    @Update("UPDATE tlc_pat SET last_used_at = #{verifiedAt} "
            + "WHERE uid = #{uid} AND id = #{id} AND expire_time > CURRENT_TIMESTAMP "
            + "AND (last_used_at IS NULL OR last_used_at <= #{cutoff})")
    int recordVerification(@Param("uid") Long uid, @Param("id") Long id,
                           @Param("verifiedAt") LocalDateTime verifiedAt, @Param("cutoff") LocalDateTime cutoff);

    /** 锁住原记录，防止与撤销并发时重新签发已失效的令牌。无需读取旧令牌明文。 */
    @Select("SELECT id, uid, client_id, name, scope, expires_in, expire_time, payload FROM tlc_pat "
            + "WHERE id = #{id} AND uid = #{uid} FOR UPDATE")
    TlcPat lockForReset(@Param("uid") Long uid, @Param("id") Long id);
}
