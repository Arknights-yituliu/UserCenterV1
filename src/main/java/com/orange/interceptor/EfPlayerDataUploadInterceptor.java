package com.orange.interceptor;

import com.orange.common.enums.ResultCode;
import com.orange.common.exception.BusinessException;
import com.orange.entity.dto.efplayer.EfPlayerDataSaveRequest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** 仅用于同步保存接口，名额覆盖读包、JSON 解析、校验和写入全过程。 */
final class EfPlayerDataUploadInterceptor implements HandlerInterceptor {

    private static final long MAX_WAIT_MILLIS = 500;

    private final Semaphore uploads;
    private final Semaphore waiters;

    EfPlayerDataUploadInterceptor(int maxConcurrentUploads) {
        if (maxConcurrentUploads < 1) {
            throw new IllegalArgumentException("终末地玩家数据上传并发上限必须大于零");
        }
        uploads = new Semaphore(maxConcurrentUploads, true);
        waiters = new Semaphore(maxConcurrentUploads);
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!"POST".equals(request.getMethod())) {
            return true;
        }
        if (request.getContentLengthLong() > EfPlayerDataSaveRequest.MAX_REQUEST_BYTES) {
            throw EfPlayerDataBodyAdvice.requestTooLarge();
        }
        try {
            // 带超时的 tryAcquire 遵循公平排队，避免新请求抢占已等待的名额。
            if (uploads.tryAcquire(0, TimeUnit.MILLISECONDS)) {
                return true;
            }
            if (!waiters.tryAcquire()) {
                throw new BusinessException(ResultCode.EF_UPLOAD_BUSY);
            }
            try {
                if (!uploads.tryAcquire(MAX_WAIT_MILLIS, TimeUnit.MILLISECONDS)) {
                    throw new BusinessException(ResultCode.EF_UPLOAD_BUSY);
                }
                return true;
            } finally {
                waiters.release();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException(ResultCode.EF_UPLOAD_BUSY);
        }
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        // Spring 仅对 preHandle 成功放行的拦截器调用 afterCompletion，包含读超时和解析异常。
        if ("POST".equals(request.getMethod())) {
            uploads.release();
        }
    }
}
