package com.orange.entity.dto.akoperator;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;

import java.util.List;

/**
 * 手动修改版干员数据保存请求参数
 *
 * <p>subaccountUid 指向本人的个人存档。
 * 传入的干员 ID 已存在则按属性比较后更新，不存在则新增；没传的 ID 不处理也不删除。</p>
 *
 * @author UserCenter
 */
public class OperatorStateManualSaveRequest {

    @NotBlank(message = "subaccountUid 不能为空")
    private String subaccountUid;

    public String getSubaccountUid() {
        return subaccountUid;
    }

    public void setSubaccountUid(String subaccountUid) {
        this.subaccountUid = subaccountUid;
    }

    /** 干员数组，空数组拒绝 */
    @NotEmpty(message = "干员数据不能为空")
    @Valid
    private List<OperatorItemRequest> operators;

    public List<OperatorItemRequest> getOperators() {
        return operators;
    }

    public void setOperators(List<OperatorItemRequest> operators) {
        this.operators = operators;
    }
}
