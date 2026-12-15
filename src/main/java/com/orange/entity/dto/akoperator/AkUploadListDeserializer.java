package com.orange.entity.dto.akoperator;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.BeanProperty;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.deser.ContextualDeserializer;
import jakarta.validation.constraints.Size;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** 复用字段的 @Size 上限，在创建第一个超额元素之前停止，避免先构建整份列表。 */
public final class AkUploadListDeserializer extends JsonDeserializer<List<?>> implements ContextualDeserializer {

    private final JsonDeserializer<Object> elementReader;
    private final int max;
    private final String field;

    public AkUploadListDeserializer() {
        this(null, 0, null);
    }

    private AkUploadListDeserializer(JsonDeserializer<Object> elementReader, int max, String field) {
        this.elementReader = elementReader;
        this.max = max;
        this.field = field;
    }

    @Override
    public JsonDeserializer<?> createContextual(DeserializationContext context, BeanProperty property)
            throws JsonMappingException {
        var reader = context.findContextualValueDeserializer(property.getType().getContentType(), property);
        return new AkUploadListDeserializer(reader, property.getAnnotation(Size.class).max(), property.getName());
    }

    @Override
    public List<?> deserialize(JsonParser parser, DeserializationContext context) throws IOException {
        if (!parser.isExpectedStartArrayToken()) {
            return context.reportInputMismatch(List.class, "%s 必须是数组", field);
        }
        // 同一请求重复提交同名数组会覆盖前一个集合，且能反复重置计数。
        if (context.getAttribute(this) != null) {
            throw new InvalidArray(parser, field + " 数组不能重复提交");
        }
        context.setAttribute(this, Boolean.TRUE);
        List<Object> entries = new ArrayList<>();
        while (parser.nextToken() != JsonToken.END_ARRAY) {
            if (entries.size() == max) {
                throw new InvalidArray(parser, field + " 不能超过" + max + "条");
            }
            if (!parser.hasToken(JsonToken.START_OBJECT)) {
                throw new InvalidArray(parser, field + " 的元素必须是对象");
            }
            entries.add(elementReader.deserialize(parser, context));
        }
        return entries;
    }

    /** 仅对明确的上传数组校验错误返回业务提示，不向调用方暴露 Jackson 的解析路径。 */
    public static final class InvalidArray extends JsonMappingException {
        private InvalidArray(JsonParser parser, String message) {
            super(parser, message);
        }
    }
}
