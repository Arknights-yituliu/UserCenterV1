package com.orange.interceptor;

import com.orange.common.enums.ResultCode;
import com.orange.common.exception.BusinessException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** 仅用于同步保存接口，名额覆盖读包、JSON 解析、校验和写入全过程。 */
final class GameUploadLimiter {

    private static final long MAX_WAIT_MILLIS = 500;

    private final Semaphore uploads;
    private final Semaphore waiters;

    GameUploadLimiter(int maxConcurrentUploads) {
        if (maxConcurrentUploads < 1) {
            throw new IllegalArgumentException("游戏数据上传并发上限必须大于零");
        }
        uploads = new Semaphore(maxConcurrentUploads, true);
        waiters = new Semaphore(maxConcurrentUploads);
    }

    /** 两类上传使用各自的整包字节上限，处理与等待名额由同一个实例持有。 */
    HandlerInterceptor interceptor(int maxBytes) {
        return new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                if ("POST".equals(request.getMethod())) {
                    GameUploadBodyAdvice.checkSize(request.getContentLengthLong(), maxBytes);
                    acquire();
                }
                return true;
            }

            @Override
            public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                        Object handler, Exception ex) {
                // Spring 仅在 preHandle 成功放行后回调，包含读取超时、解析及写入异常。
                if ("POST".equals(request.getMethod())) {
                    uploads.release();
                }
            }
        };
    }

    private void acquire() {
        try {
            // 带超时的 tryAcquire 遵循公平排队，避免新请求抢占已等待的名额。
            if (uploads.tryAcquire(0, TimeUnit.MILLISECONDS)) {
                return;
            }
            if (!waiters.tryAcquire()) {
                throw new BusinessException(ResultCode.GAME_UPLOAD_BUSY);
            }
            try {
                if (!uploads.tryAcquire(MAX_WAIT_MILLIS, TimeUnit.MILLISECONDS)) {
                    throw new BusinessException(ResultCode.GAME_UPLOAD_BUSY);
                }
            } finally {
                waiters.release();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ResultCode.GAME_UPLOAD_BUSY);
        }
    }
}
