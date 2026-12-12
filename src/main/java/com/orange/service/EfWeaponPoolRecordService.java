package com.orange.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.orange.common.util.IdGenerator;
import com.orange.common.util.LogUtil;
import com.orange.entity.dto.efpool.EfEndfieldUserInfoDTO;
import com.orange.entity.dto.efpool.EfWeaponPoolRecordDTO;
import com.orange.entity.dto.efpool.EfWeaponPoolRecordResponseDTO;
import com.orange.entity.po.EfWeaponPoolRecord;
import com.orange.mapper.ef.EfWeaponPoolRecordMapper;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 武器寻访记录导入服务
 *
 * <p>拉取终末地武器寻访记录接口并分批写入 ef_weapon_pool_record：
 * 先取最新一页，再按 5 递减补齐数据库缺失的历史记录。</p>
 *
 * @author UserCenter
 */
@Service
public class EfWeaponPoolRecordService {

    /** 武器寻访记录接口地址 */
    private static final String WEAPON_RECORD_API = "https://ef-webview.hypergryph.com/api/record/weapon";

    private final EfWeaponPoolRecordMapper weaponPoolRecordMapper;
    private final TaskExecutor taskExecutor;
    private final ObjectMapper objectMapper;
    private final IdGenerator idGenerator = IdGenerator.getInstance();

    /**
     * 构造器注入依赖
     *
     * @param weaponPoolRecordMapper 武器寻访记录 Mapper
     * @param taskExecutor           后台任务执行器，用于并发请求历史分页
     * @param objectMapper           JSON 序列化器
     */
    public EfWeaponPoolRecordService(EfWeaponPoolRecordMapper weaponPoolRecordMapper,
                                     TaskExecutor taskExecutor,
                                     ObjectMapper objectMapper) {
        this.weaponPoolRecordMapper = weaponPoolRecordMapper;
        this.taskExecutor = taskExecutor;
        this.objectMapper = objectMapper;
    }

    /**
     * 拉取并保存指定角色的全部武器寻访记录
     *
     * @param userInfo 玩家角色信息（含 u8Token 与 roleId）
     */
    public void saveWeaponPoolRecordAsync(EfEndfieldUserInfoDTO userInfo) {
        long startTime = System.currentTimeMillis();
        String roleId = userInfo.getRoleId();
        String u8Token = userInfo.getU8Token();
        List<EfWeaponPoolRecord> records = new ArrayList<>();
        LogUtil.info(EfWeaponPoolRecordService.class, "roleId：{} 开始处理武器寻访记录导入任务", roleId);

        try {
            Integer existingMaxSeqId = weaponPoolRecordMapper.getMaxSeqIdNumber(roleId);
            EfWeaponPoolRecordResponseDTO firstPage = requestWeaponPoolRecordApi(u8Token, null);
            if (!isUsable(firstPage)) {
                LogUtil.info(EfWeaponPoolRecordService.class, "roleId：{} 暂无武器寻访记录", roleId);
                return;
            }

            List<EfWeaponPoolRecordDTO> firstPageList = firstPage.getData().getList();
            append(records, firstPage, roleId);
            String lastSeqId = firstPageList.get(firstPageList.size() - 1).getSeqId();
            var pages = new EfPoolRecordImport<EfWeaponPoolRecordResponseDTO>(taskExecutor);
            pages.submit(lastSeqId, existingMaxSeqId, seqId -> requestWeaponPoolRecordApi(u8Token, seqId));
            pages.forEachPage(page -> append(records, page, roleId));
        } catch (Exception e) {
            LogUtil.error(EfWeaponPoolRecordService.class, "roleId：" + roleId + " 武器寻访记录导入失败", e);
        }

        int submitted = EfPoolRecordImport.writeBatches(records, "武器", batch -> {
            weaponPoolRecordMapper.batchInsert(batch);
            return batch.size();
        });
        LogUtil.info(EfWeaponPoolRecordService.class, "roleId：{} 武器寻访记录导入结束，提交 {} 条，耗时 {} ms",
                roleId, submitted, System.currentTimeMillis() - startTime);
    }

    private void append(List<EfWeaponPoolRecord> rows, EfWeaponPoolRecordResponseDTO page, String roleId) {
        if (isUsable(page)) {
            for (EfWeaponPoolRecordDTO dto : page.getData().getList()) {
                rows.add(convertToEntity(dto, roleId));
            }
        }
    }

    /**
     * 查询指定角色的全部武器寻访记录
     *
     * @param roleId 终末地游戏内角色 UID
     * @return 寻访记录列表，无数据时返回空列表
     */
    public List<EfWeaponPoolRecord> listByRoleId(String roleId) {
        LambdaQueryWrapper<EfWeaponPoolRecord> queryWrapper = new LambdaQueryWrapper<>();
        queryWrapper.eq(EfWeaponPoolRecord::getRoleId, roleId);
        return weaponPoolRecordMapper.selectList(queryWrapper);
    }

    /**
     * 请求终末地武器寻访记录接口
     *
     * @param u8Token 用于鉴权的 u8Token
     * @param seqId   分页序列 ID，为 null 时取最新一页
     * @return 接口响应，未取得有效响应时返回 null
     */
    private EfWeaponPoolRecordResponseDTO requestWeaponPoolRecordApi(String u8Token, String seqId) {
        return EfPoolRecordImport.request(WEAPON_RECORD_API, u8Token, null, seqId,
                objectMapper, EfWeaponPoolRecordResponseDTO.class);
    }

    /**
     * 判断响应是否包含可用的寻访记录
     *
     * @param response 接口响应
     * @return true=成功且有记录
     */
    private boolean isUsable(EfWeaponPoolRecordResponseDTO response) {
        return response != null
                && response.getCode() != null && response.getCode() == 0
                && response.getData() != null
                && response.getData().getList() != null
                && !response.getData().getList().isEmpty();
    }

    /**
     * 把单条武器寻访记录 DTO 转换为数据库实体
     *
     * @param dto    单条记录
     * @param roleId 终末地游戏内角色 UID
     * @return 数据库实体
     */
    private EfWeaponPoolRecord convertToEntity(EfWeaponPoolRecordDTO dto, String roleId) {
        return new EfWeaponPoolRecord(
                idGenerator.nextId(),
                roleId,
                dto.getPoolId(),
                dto.getPoolName(),
                dto.getWeaponId(),
                dto.getWeaponName(),
                dto.getWeaponType(),
                dto.getRarity(),
                dto.getIsNew(),
                dto.getGachaTs(),
                dto.getSeqId(),
                EfPoolRecordImport.LANG,
                EfPoolRecordImport.SERVER_ID
        );
    }
}
