package com.orange.common.exception;

import com.orange.common.enums.ResultCode;
import com.orange.common.util.LogUtil;
import com.orange.common.util.Result;
import com.orange.controller.oauth.OAuthAkAccountController;
import com.orange.controller.user.AkAccountController;
import com.orange.controller.user.EfPlayerDataController;
import com.orange.entity.dto.akoperator.AkUploadListDeserializer;
import com.orange.entity.vo.akoperator.RetryAfterVO;
import org.springframework.core.annotation.Order;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 游戏账号与干员数据接口的限定范围异常处理器
 *
 * <p>该业务由应用处理的成功与失败统一使用 HTTP 200，客户端只看 JSON 的 code；
 * 项目 {@link GlobalExceptionHandler} 对部分参数异常仍返回 HTTP 400，因此这里只针对
 * {@link AkAccountController} 与 {@link OAuthAkAccountController} 覆盖其转换方式，
 * 不改动其他业务的返回行为。</p>
 *
 * <p>发生在接口方法之前的登录鉴权失败（拦截器抛出的 {@link BusinessException}）同样由本处理器转换，
 * 因为异常解析时处理器方法已知。</p>
 *
 * @author UserCenter
 */
@Order(0)
@RestControllerAdvice(assignableTypes = {AkAccountController.class, OAuthAkAccountController.class,
        EfPlayerDataController.class})
public class AkAccountExceptionHandler {

    /**
     * 处理游戏数据接口限流，业务码由调用方的限流策略指定，建议等待秒数通过 data.retryAfterSeconds 返回。
     *
     * @param e 限流异常
     * @return HTTP 200 + 限流业务码与等待秒数
     */
    @ExceptionHandler(RateLimitedException.class)
    public Result<RetryAfterVO> handleRateLimited(RateLimitedException e) {
        return Result.error(e.getCode(), e.getMessage(), new RetryAfterVO(e.getRetryAfterSeconds()));
    }

    /**
     * 处理业务异常（未登录、未绑定、限流设施不可用、冲突重试耗尽等）
     *
     * @param e 业务异常
     * @return HTTP 200 + 业务码
     */
    @ExceptionHandler(BusinessException.class)
    public Result<Void> handleBusinessException(BusinessException e) {
        return Result.error(e.getCode(), e.getMessage());
    }

    /**
     * 处理请求体读取失败（JSON 语法错误、字段类型非法）。
     *
     * @param e 请求体不可读异常
     * @return HTTP 200 + 业务码 10002
     */
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public Result<Void> handleMessageNotReadable(HttpMessageNotReadableException e) {
        if (e.getMostSpecificCause() instanceof AkUploadListDeserializer.InvalidArray error) {
            return Result.error(ResultCode.PARAM_VALID_ERROR.getCode(), error.getOriginalMessage());
        }
        LogUtil.debug(AkAccountExceptionHandler.class, "干员接口请求体解析失败", e);
        return Result.error(ResultCode.PARAM_VALID_ERROR.getCode(), "请求体格式错误或字段类型非法");
    }

    /**
     * 处理请求体参数校验失败（@RequestBody 上的 Bean Validation）
     *
     * @param e 参数校验异常
     * @return HTTP 200 + 业务码 10002 与首个字段错误消息
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public Result<Void> handleArgumentNotValid(MethodArgumentNotValidException e) {
        return Result.error(ResultCode.PARAM_VALID_ERROR.getCode(), firstFieldMessage(e));
    }

    /**
     * 处理参数绑定校验失败
     *
     * @param e 绑定异常
     * @return HTTP 200 + 业务码 10002 与首个字段错误消息
     */
    @ExceptionHandler(BindException.class)
    public Result<Void> handleBindException(BindException e) {
        return Result.error(ResultCode.PARAM_VALID_ERROR.getCode(), firstFieldMessage(e));
    }

    /**
     * 处理缺失的必填查询参数。
     *
     * @param e 缺失查询参数异常
     * @return HTTP 200 + 业务码 10002
     */
    @ExceptionHandler(MissingServletRequestParameterException.class)
    public Result<Void> handleMissingRequestParameter(MissingServletRequestParameterException e) {
        return Result.error(ResultCode.PARAM_VALID_ERROR.getCode(), e.getParameterName() + " 不能为空");
    }

    /**
     * 兜底处理未知异常，保证本接口任何应用内失败都返回 HTTP 200 + 业务码，且不泄露堆栈
     *
     * @param e 系统异常
     * @return HTTP 200 + 业务码 40001
     */
    @ExceptionHandler(Exception.class)
    public Result<Void> handleException(Exception e) {
        LogUtil.error(AkAccountExceptionHandler.class, "干员数据接口系统异常", e);
        return Result.error(ResultCode.SYSTEM_ERROR);
    }

    /**
     * 提取首个字段错误消息，无字段错误时返回默认提示
     *
     * @param e 绑定异常
     * @return 错误消息
     */
    private String firstFieldMessage(BindException e) {
        FieldError fieldError = e.getBindingResult().getFieldError();
        return fieldError == null ? ResultCode.PARAM_VALID_ERROR.getMessage() : fieldError.getDefaultMessage();
    }

}
