package com.orange.entity.vo.efplayer;

import com.fasterxml.jackson.annotation.JsonInclude;

/** 已保存的档案备注，清空后仍返回 note 字段。 */
public record EfAccountNoteVO(
        String roleId, String serverId, @JsonInclude(JsonInclude.Include.ALWAYS) String note) {}
