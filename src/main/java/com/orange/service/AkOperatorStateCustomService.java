package com.orange.service;

import com.orange.entity.dto.akoperator.OperatorItemRequest;
import com.orange.entity.vo.akoperator.AkProfileCreateResultVO;
import com.orange.entity.vo.akoperator.OperatorSaveResultVO;
import com.orange.entity.vo.akoperator.OperatorVO;

import java.util.List;

/** 明日方舟个人存档管理和干员读写。 */
public interface AkOperatorStateCustomService {

    AkProfileCreateResultVO createProfile(Long uid, String subaccountUid, String source, String note);

    void deleteProfile(Long uid, String subaccountUid, String source);

    /**
     * 读取当前用户的个人存档干员数据
     *
     * @param uid 用户中心 UID
     * @param source 账号列表返回的存档来源，PAT 按存档 UID 读取时传 null
     * @return 个人存档干员列表，无数据时返回空列表
     */
    List<OperatorVO> listCustomOperators(Long uid, String subaccountUid, String source);

    /**
     * 保存当前用户的个人存档干员数据：有则按属性比较后更新，无则新增，未传入的记录不处理
     *
     * @param uid     用户中心 UID
     * @param subaccountUid 个人存档 UID
     * @param operators 干员列表
     * @return 新增/更新/未变更条数统计
     */
    OperatorSaveResultVO saveCustomOperators(Long uid, String subaccountUid, List<OperatorItemRequest> operators);
}
