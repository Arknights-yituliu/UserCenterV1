package com.orange.controller;

import com.orange.common.util.Result;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;

/** 用户、OAuth 和 PAT 的游戏数据读取响应只允许私人缓存，复用前必须回源校验。 */
public final class GameDataResponse {
    private GameDataResponse() {}

    public static <T> ResponseEntity<Result<T>> ok(T data) {
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "private, no-cache")
                .body(Result.success(data));
    }
}
