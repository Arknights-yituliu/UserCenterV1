package com.orange.service;

import com.orange.entity.dto.efplayer.EfPlayerDataSaveRequest;
import com.orange.entity.vo.efplayer.EfAccountNoteVO;
import com.orange.entity.vo.efplayer.EfAccountVO;
import com.orange.entity.vo.efplayer.EfPlayerDataSaveResultVO;
import com.orange.entity.vo.efplayer.EfPlayerDataVO;
import com.orange.entity.vo.efplayer.EfUserAccountVO;

import java.util.List;

/**
 * 终末地玩家数据服务
 *
 * <p>归属规则：uid 取自可信登录上下文；玩家数据按 role_id + server_id 只存一份，
 * 由全部绑定用户共享，当前用户首次上传时建立绑定。</p>
 *
 * @author UserCenter
 */
public interface EfPlayerDataService {

    /**
     * 查询当前用户已绑定的终末地角色列表，按最近导入时间倒序
     *
     * @param uid 用户中心 UID
     * @return 已绑定角色列表（不含玩家数据正文），无绑定关系时返回空列表
     */
    List<EfAccountVO> listBoundAccounts(Long uid);

    /** 用户自助角色列表，包含本人在每条绑定上保存的备注。 */
    List<EfUserAccountVO> listUserAccounts(Long uid);

    /** 删除本人的档案和专属 PAT，最后一个用户解绑时移除该服角色的共享数据。 */
    void deleteProfile(Long uid, String roleId, String serverId);

    /** 更新本人既有绑定的备注。空字符串清空。 */
    EfAccountNoteVO updateAccountNote(Long uid, String roleId, String serverId, String note);

    /**
     * 读取玩家数据：指定角色时校验绑定归属，未指定时读取已绑定角色中最近保存的数据
     *
     * @param uid      用户中心 UID
     * @param roleId   终末地游戏内角色 UID，省略或空串时读取最新玩家数据
     * @param serverId 服务器 ID，指定角色时省略按空串处理；未指定角色时不可单独指定
     * @return 玩家数据；指定角色已绑定但数据行缺失时返回 null，默认读取无可用数据时返回参数错误
     */
    EfPlayerDataVO getPlayerData(Long uid, String roleId, String serverId);

    /**
     * 保存终末地玩家数据：整份 JSON 文本直接落库，已存在则覆盖
     *
     * @param uid     用户中心 UID
     * @param request 保存参数（角色标识 + JSON 玩家数据）
     * @return 本次写入的角色标识与保存时间
     */
    EfPlayerDataSaveResultVO savePlayerData(Long uid, EfPlayerDataSaveRequest request);
}
