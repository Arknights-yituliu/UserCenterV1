package com.orange.mapper.ef;

import org.apache.ibatis.annotations.*;

@Mapper
public interface EfGachaIncomeTaskMapper {
    record Progress(String id, String state, int pages, int inserted, long started) {}

    @Insert("INSERT INTO ef_gacha_income_task(task_id, owner_uid, state, started) VALUES(#{id}, #{uid}, 'running', #{now})")
    void create(@Param("uid") long uid, @Param("id") String id, @Param("now") long now);

    @Select("SELECT task_id AS id, state, pages, inserted, started FROM ef_gacha_income_task "
            + "WHERE owner_uid = #{uid} AND task_id = #{id}")
    Progress find(@Param("uid") long uid, @Param("id") String id);

    String RUNNING = " WHERE owner_uid = #{uid} AND task_id = #{id} AND state = 'running'";

    @Update("UPDATE ef_gacha_income_task SET role_id = #{role}" + RUNNING)
    int bindRole(@Param("uid") long uid, @Param("id") String id, @Param("role") String role);

    @Update("UPDATE ef_gacha_income_task SET pages = #{pages}, inserted = #{inserted}" + RUNNING)
    int progress(@Param("uid") long uid, @Param("id") String id,
                 @Param("pages") int pages, @Param("inserted") int inserted);

    @Update("UPDATE ef_gacha_income_task SET state = #{state}, failure_reason = #{reason}, "
            + "error_response = #{response,jdbcType=LONGVARCHAR}, pages = #{pages}, inserted = #{inserted}, "
            + "finished = #{now}" + RUNNING)
    int finish(@Param("uid") long uid, @Param("id") String id, @Param("state") String state,
               @Param("reason") String reason, @Param("response") String response,
               @Param("pages") int pages,
               @Param("inserted") int inserted, @Param("now") long now);

    @Update("UPDATE ef_gacha_income_task SET state = 'failed', failure_reason = '任务超时或服务中断', "
            + "finished = #{now} WHERE state = 'running' AND started < #{cutoff}")
    int expire(@Param("cutoff") long cutoff, @Param("now") long now);
}
