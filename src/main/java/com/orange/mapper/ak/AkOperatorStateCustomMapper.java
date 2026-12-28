package com.orange.mapper.ak;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.orange.entity.po.AkOperatorStateCustom;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.Collection;
import java.util.List;

/**
 * 个人存档干员数据 Mapper（ak_operator_state_custom）
 *
 * <p>全量读取走唯一键 {@code uk_subaccount_operator} 的 subaccountUid 范围扫描；保存时按提交条数
 * 选择全量读取或 operator_id IN (...) 点查，比较后只写入新增行与属性变化行。</p>
 *
 * @author UserCenter
 */
@Mapper
public interface AkOperatorStateCustomMapper extends BaseMapper<AkOperatorStateCustom> {

    @Delete("DELETE FROM ak_operator_state_custom WHERE subaccount_uid = #{subaccountUid}")
    int deleteBySubaccountUid(@Param("subaccountUid") String subaccountUid);

    /**
     * 全量读取某存档的个人存档干员数据（按干员编码排序，保证响应顺序稳定）
     *
     * @param subaccountUid 子账号 UID
     * @return 个人存档干员记录列表，无数据时返回空列表
     */
    @Select("SELECT * FROM ak_operator_state_custom WHERE subaccount_uid = #{subaccountUid} ORDER BY operator_id")
    List<AkOperatorStateCustom> selectBySubaccountUid(@Param("subaccountUid") String subaccountUid);

    /**
     * 点查某存档下指定干员编码的个人存档记录（少量提交时使用）
     *
     * @param subaccountUid         子账号 UID
     * @param operatorIds 干员编码集合，调用方保证非空
     * @return 个人存档干员记录列表
     */
    @Select("<script>SELECT * FROM ak_operator_state_custom WHERE subaccount_uid = #{subaccountUid} AND operator_id IN "
            + "<foreach collection='operatorIds' item='item' open='(' separator=',' close=')'>#{item}</foreach>"
            + "</script>")
    List<AkOperatorStateCustom> selectBySubaccountUidAndIds(@Param("subaccountUid") String subaccountUid,
                                            @Param("operatorIds") Collection<String> operatorIds);

    /**
     * 批量插入个人存档干员记录（调用方按每批约 100 行切片）
     *
     * @param items 待插入记录，调用方保证非空且数值字段已归一化
     * @return 影响行数
     */
    @Insert("<script>INSERT INTO ak_operator_state_custom "
            + "(subaccount_uid, operator_id, owned, rarity, level, evolve_phase, main_skill_level, "
            + "skill1, skill2, skill3, equip_x, equip_y, equip_d, equip_a, equip_b, "
            + "potential_rank, favor_percent, updated_at) VALUES "
            + "<foreach collection='items' item='it' separator=','>"
            + "(#{it.subaccountUid}, #{it.operatorId}, #{it.owned}, #{it.rarity}, #{it.level}, #{it.evolvePhase}, "
            + "#{it.mainSkillLevel}, #{it.skill1}, #{it.skill2}, #{it.skill3}, #{it.equipX}, "
            + "#{it.equipY}, #{it.equipD}, #{it.equipA}, #{it.equipB}, #{it.potentialRank}, "
            + "COALESCE(#{it.favorPercent}, 0), #{it.updatedAt})"
            + "</foreach></script>")
    int batchInsert(@Param("items") List<AkOperatorStateCustom> items);

    /**
     * 按数据库行 ID 更新属性实际变化的个人存档记录，并刷新变更时间
     *
     * @param record 记录（需含 id、subaccountUid、owned 与全部已归一化数值字段、updatedAt）
     * @return 影响行数
     */
    @Update("UPDATE ak_operator_state_custom SET owned = #{owned}, rarity = #{rarity}, level = #{level}, "
            + "evolve_phase = #{evolvePhase}, main_skill_level = #{mainSkillLevel}, "
            + "skill1 = #{skill1}, skill2 = #{skill2}, skill3 = #{skill3}, "
            + "equip_x = #{equipX}, equip_y = #{equipY}, equip_d = #{equipD}, "
            + "equip_a = #{equipA}, equip_b = #{equipB}, potential_rank = #{potentialRank}, "
            + "favor_percent = COALESCE(#{favorPercent}, favor_percent), "
            + "updated_at = #{updatedAt} WHERE id = #{id} AND subaccount_uid = #{subaccountUid}")
    int updateCustom(AkOperatorStateCustom record);
}
