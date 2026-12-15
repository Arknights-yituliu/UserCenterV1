package com.orange.interceptor;

import com.orange.common.enums.ResultCode;
import com.orange.common.exception.BusinessException;
import com.orange.entity.dto.akoperator.OperatorSaveRequest;
import com.orange.entity.dto.efplayer.EfPlayerDataSaveRequest;
import com.orange.entity.dto.efplayer.EfPlayerDataSaveRequest;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.MappingJacksonInputMessage;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 先核对整个请求体的实际字节数，避免 Jackson 读到根对象末尾就停止，漏掉超长尾部。 */
@ControllerAdvice
public class GameUploadBodyAdvice extends RequestBodyAdviceAdapter {

    private static final int BLOCK_BYTES = 64 * 1024;

    @Override
    public boolean supports(MethodParameter parameter, Type targetType,
                            Class<? extends HttpMessageConverter<?>> converterType) {
        return targetType == OperatorSaveRequest.class || targetType == EfPlayerDataSaveRequest.class;
    }

    @Override
    public HttpInputMessage beforeBodyRead(HttpInputMessage message, MethodParameter parameter, Type targetType,
                                           Class<? extends HttpMessageConverter<?>> converterType) throws IOException {
        int limit = targetType == OperatorSaveRequest.class
                ? OperatorSaveRequest.MAX_REQUEST_BYTES : EfPlayerDataSaveRequest.MAX_REQUEST_BYTES;
        long length = message.getHeaders().getContentLength();
        checkSize(length, limit);
        return new MappingJacksonInputMessage(readBounded(message.getBody(), length, limit), message.getHeaders());
    }

    // 分块回放，避免整包大数组和扩容复制。声明长度仅用于估计分块大小。
    private InputStream readBounded(InputStream input, long length, int limit) throws IOException {
        List<InputStream> blocks = new ArrayList<>();
        int remaining = limit;
        while (remaining > 0) {
            int size = Math.min(remaining, BLOCK_BYTES);
            if (length > 0 && length < size) {
                size = (int) length + 1;
            }
            byte[] block = new byte[size];
            int count = input.readNBytes(block, 0, size);
            blocks.add(new ByteArrayInputStream(block, 0, count));
            remaining -= count;
            if (count < size) {
                break;
            }
            length -= count;
        }
        if (remaining == 0 && input.read() != -1) {
            throw requestTooLarge(limit);
        }
        return new SequenceInputStream(Collections.enumeration(blocks));
    }

    static void checkSize(long length, int limit) {
        if (length > limit) {
            throw requestTooLarge(limit);
        }
    }

    private static BusinessException requestTooLarge(int limit) {
        return new BusinessException(ResultCode.PARAM_VALID_ERROR, "游戏数据请求体不能超过" + limit + "字节");
    }
}
