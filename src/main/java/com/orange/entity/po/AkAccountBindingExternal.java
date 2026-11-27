package com.orange.entity.po;

import java.time.LocalDateTime;

/** 个人存档列表投影。 */
public record AkAccountBindingExternal(Long id, String profileUid, String origin,
                                LocalDateTime createTime, LocalDateTime updateTime) {}
