package com.orange.mapper.ef;

import com.orange.entity.dto.efplayer.EfGachaIncomeEntry;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

@Mapper
public interface EfGachaIncomeMapper {
    @Insert("""
            <script>
            INSERT IGNORE INTO ef_gacha_income
                (role_id, seq_id, resource_type, event_time, amount, source)
            VALUES
            <foreach collection="records" item="row" separator=",">
                (#{roleId}, #{row.seqId},
                 #{row.key}, #{row.time}, #{row.amount}, #{row.source})
            </foreach>
            </script>
            """)
    int insertBatch(@Param("roleId") String roleId, @Param("records") List<EfGachaIncomeEntry> records);

    String RECENT = """
            FROM ef_gacha_income i
            JOIN ef_account_binding b ON b.role_id = i.role_id
            WHERE i.role_id = #{roleId} AND b.server_id = '1'
              AND b.owner_uid = #{ownerUid} AND b.owner_uid > 0
              AND i.event_time BETWEEN #{start} AND #{end}
            """;

    @Select("SELECT i.seq_id, i.resource_type, i.event_time, i.amount, i.source " + RECENT
            + " ORDER BY i.event_time DESC, i.seq_id, i.resource_type")
    List<EfGachaIncomeEntry> read(@Param("roleId") String roleId, @Param("ownerUid") long ownerUid,
                                  @Param("start") long start, @Param("end") long end);

    @Select("SELECT CONCAT(i.resource_type, ':', i.seq_id) " + RECENT)
    List<String> keys(@Param("roleId") String roleId, @Param("ownerUid") long ownerUid,
                      @Param("start") long start, @Param("end") long end);
}
