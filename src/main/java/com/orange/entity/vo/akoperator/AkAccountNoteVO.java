package com.orange.entity.vo.akoperator;

import com.fasterxml.jackson.annotation.JsonInclude;

/** 返回已保存的备注，清空后 note 为 null。 */
public record AkAccountNoteVO(
        String akUid, String source, @JsonInclude(JsonInclude.Include.ALWAYS) String note) {}
