package com.orange.entity.vo.efplayer;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonUnwrapped;

/** 用户自助列表额外返回本人备注和玩家数据导入状态，供云端读取页筛选。 */
public record EfUserAccountVO(
        @JsonUnwrapped EfAccountVO account, @JsonInclude(JsonInclude.Include.ALWAYS) String note,
        boolean playerDataImported) {}
