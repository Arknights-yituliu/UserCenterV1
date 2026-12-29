package com.orange.common.exception;

import com.orange.common.enums.ResultCode;
import com.orange.common.util.LogUtil;
import com.orange.common.util.Result;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.HandlerMapping;

import java.util.UUID;

/** 两套 MVC 异常处理器共用的请求诊断与系统错误处理。 */
public abstract class RequestExceptionHandler {

    protected HttpStatus requestErrorStatus(HttpStatus status) {
        return status;
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<Result<Void>> handleMethod(HttpRequestMethodNotSupportedException e,
                                                     ServletWebRequest request) {
        String message = "不支持的请求方法";
        if (e.getSupportedMethods() != null) {
            message += "，请使用 " + String.join(" / ", e.getSupportedMethods());
        }
        return ResponseEntity.status(requestErrorStatus(HttpStatus.METHOD_NOT_ALLOWED))
                .headers(e.getHeaders())
                .body(requestError(request, e, message));
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<Result<Void>> handleContentType(HttpMediaTypeNotSupportedException e,
                                                          ServletWebRequest request) {
        String message = "不支持的 Content-Type";
        if (!e.getSupportedMediaTypes().isEmpty()) {
            message += "，支持的类型为 " + e.getSupportedMediaTypes();
        }
        return ResponseEntity.status(requestErrorStatus(HttpStatus.UNSUPPORTED_MEDIA_TYPE))
                .headers(e.getHeaders())
                .body(requestError(request, e, message));
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<Result<Void>> handleMissingParameter(MissingServletRequestParameterException e,
                                                               ServletWebRequest request) {
        return ResponseEntity.status(requestErrorStatus(HttpStatus.BAD_REQUEST))
                .body(requestError(request, e, e.getParameterName() + " 不能为空"));
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Result<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException e,
                                                           ServletWebRequest request) {
        return ResponseEntity.status(requestErrorStatus(HttpStatus.BAD_REQUEST))
                .body(requestError(request, e, e.getName() + " 参数类型错误"));
    }

    private Result<Void> requestError(ServletWebRequest request, Exception e, String message) {
        return recordError(request, e, Result.error(ResultCode.PARAM_VALID_ERROR.getCode(), message));
    }

    @ExceptionHandler(BusinessException.class)
    public Result<Void> handleBusinessException(BusinessException e, ServletWebRequest request) {
        Result<Void> result = Result.error(e.getCode(), e.getMessage());
        return e.getCode() == ResultCode.SYSTEM_ERROR.getCode() ? recordError(request, e, result) : result;
    }

    @ExceptionHandler(Exception.class)
    public Result<Void> handleException(Exception e, ServletWebRequest request) {
        return recordError(request, e, Result.error(ResultCode.SYSTEM_ERROR));
    }

    /** 编号由服务端生成。优先记录路由模板，不采集凭证、查询串和请求体。 */
    protected Result<Void> recordError(ServletWebRequest request, Exception e, Result<Void> result) {
        String id = UUID.randomUUID().toString();
        result.setRequestId(id);
        var response = request.getResponse();
        if (response != null) {
            response.setHeader("X-Request-Id", id);
        }
        var http = request.getRequest();
        Object route = http.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        String context = "requestId=" + id + " method=" + http.getMethod()
                + " path=" + (route != null ? route : http.getRequestURI().replaceAll(";[^/]*", ""))
                + " code=" + result.getCode() + " exception=" + e.getClass().getSimpleName();
        if (e instanceof HttpMediaTypeNotSupportedException media && media.getContentType() != null) {
            // 只记录类型，不记录分隔符等自定义参数。
            var type = media.getContentType();
            context += " contentType=" + type.getType() + "/" + type.getSubtype()
                    + " contentLength=" + http.getContentLengthLong();
        }
        if (result.getCode() == ResultCode.SYSTEM_ERROR.getCode()) {
            LogUtil.error(getClass(), "系统异常 " + context, e);
        } else {
            // 参数异常可能在消息中带有原始值，不输出异常对象。
            LogUtil.warn(getClass(), "请求错误 {}", context);
        }
        return result;
    }
}
