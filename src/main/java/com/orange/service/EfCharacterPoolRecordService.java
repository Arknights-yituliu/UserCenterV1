package com.orange.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.orange.common.util.EfPoolRecordUtil;
import com.orange.common.util.IdGenerator;
import com.orange.common.util.LogUtil;
import com.orange.entity.dto.efpool.EfCharacterPoolRecordDTO;
import com.orange.entity.dto.efpool.EfCharacterPoolRecordResponseDTO;
import com.orange.entity.dto.efpool.EfEndfieldUserInfoDTO;
import com.orange.entity.po.EfCharacterPoolRecord;
import com.orange.mapper.ef.EfCharacterPoolRecordMapper;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 干员寻访记录导入服务
 *
 * <p>按卡池类型并发拉取终末地寻访记录接口，再分批写入 ef_character_pool_record。
 * 首次请求不传 seq_id 取最新一页，随后按 5 递减补齐全量历史记录。</p>
 *
 * <p>上游 list 会混入赠礼类记录（特许寻访满 60 抽赠送寻访情报书，kind=gift_intel_book），
 * 这类记录没有 charId / charName，落库时以 kind 作为 gift_ 前缀的伪角色编码保留，
 * 既避免产生空值行，也不丢记录条数。</p>
 *
 * @author UserCenter
 */
@Service
public class EfCharacterPoolRecordService {

    /** 特许寻访 */
    private static final String SPECIAL_POOL_TYPE = "E_CharacterGachaPoolType_Special";

    /** 重构寻访（同角色复刻卡池，按版本号聚合） */
    private static final String RERUN_POOL_TYPE = "E_CharacterGachaPoolType_Rerun";

    /** 辉光庆典（联合寻访，多 UP 六星卡池） */
    private static final String JOINT_POOL_TYPE = "E_CharacterGachaPoolType_Joint";

    /** 基础寻访（常驻） */
    private static final String STANDARD_POOL_TYPE = "E_CharacterGachaPoolType_Standard";

    /** 启程寻访（新手） */
    private static final String BEGINNER_POOL_TYPE = "E_CharacterGachaPoolType_Beginner";

    /** 新手卡池已有记录数达到该值后不再重复拉取 */
    private static final long BEGINNER_POOL_COMPLETE_COUNT = 40L;

    /** 干员寻访记录接口地址 */
    private static final String CHARACTER_RECORD_API = "https://ef-webview.hypergryph.com/api/record/char";

    private final EfCharacterPoolRecordMapper characterPoolRecordMapper;
    private final TaskExecutor taskExecutor;
    private final ObjectMapper objectMapper;
    private final IdGenerator idGenerator = IdGenerator.getInstance();

    /**
     * 构造器注入依赖
     *
     * @param characterPoolRecordMapper 干员寻访记录 Mapper
     * @param taskExecutor              后台任务执行器，用于并发请求不同卡池分页
     * @param objectMapper              JSON 序列化器
     */
    public EfCharacterPoolRecordService(EfCharacterPoolRecordMapper characterPoolRecordMapper,
                                        TaskExecutor taskExecutor,
                                        ObjectMapper objectMapper) {
        this.characterPoolRecordMapper = characterPoolRecordMapper;
        this.taskExecutor = taskExecutor;
        this.objectMapper = objectMapper;
    }

    /**
     * 拉取并保存指定角色的全部干员寻访记录
     *
     * <p>逐个卡池类型取第一页，随后并发补齐历史分页；单个卡池类型无记录时跳过，
     * 不影响其它卡池类型导入。</p>
     *
     * @param userInfo 玩家角色信息（含 u8Token 与 roleId）
     */
    public void saveCharacterPoolRecordAsync(EfEndfieldUserInfoDTO userInfo) {
        long startTime = System.currentTimeMillis();
        String roleId = userInfo.getRoleId();
        String u8Token = userInfo.getU8Token();
        CharacterRecords records = new CharacterRecords(roleId);
        LogUtil.info(EfCharacterPoolRecordService.class, "roleId：{} 开始处理干员寻访记录导入任务", roleId);

        try {
            var pages = new EfPoolRecordImport<EfCharacterPoolRecordResponseDTO>(taskExecutor);
            List<String> poolTypes = activePoolTypes(roleId);
            for (String poolType : poolTypes) {
                EfCharacterPoolRecordResponseDTO firstPage = requestCharacterPoolRecordApi(u8Token, poolType, null);
                if (!isUsable(firstPage)) {
                    LogUtil.info(EfCharacterPoolRecordService.class,
                            "roleId：{} 卡池类型 {} 暂无寻访记录，跳过", roleId, poolType);
                    continue;
                }

                List<EfCharacterPoolRecordDTO> firstPageList = firstPage.getData().getList();
                records.append(firstPage);
                String lastSeqId = firstPageList.get(firstPageList.size() - 1).getSeqId();
                Integer existing = characterPoolRecordMapper.getMaxSeqIdNumberByPoolType(roleId, poolType);
                pages.submit(lastSeqId, existing, seqId -> requestCharacterPoolRecordApi(u8Token, poolType, seqId));
            }
            pages.forEachPage(records::append);
        } catch (Exception e) {
            LogUtil.error(EfCharacterPoolRecordService.class, "roleId：" + roleId + " 干员寻访记录导入失败", e);
        }

        int affected = EfPoolRecordImport.writeBatches(records.rows, "干员", characterPoolRecordMapper::batchUpsert);
        LogUtil.info(EfCharacterPoolRecordService.class,
                "roleId：{} 干员寻访记录导入结束，待写入 {} 条，影响 {} 行，赠礼 {} 条，跳过 {} 条，耗时 {} ms",
                roleId, records.rows.size(), affected, records.gifts, records.skipped, System.currentTimeMillis() - startTime);
    }

    private List<String> activePoolTypes(String roleId) {
        List<String> poolTypes = new ArrayList<>(List.of(SPECIAL_POOL_TYPE, RERUN_POOL_TYPE,
                JOINT_POOL_TYPE, STANDARD_POOL_TYPE));
        LambdaQueryWrapper<EfCharacterPoolRecord> beginnerWrapper = new LambdaQueryWrapper<>();
        beginnerWrapper.eq(EfCharacterPoolRecord::getRoleId, roleId)
                .eq(EfCharacterPoolRecord::getPoolType, BEGINNER_POOL_TYPE)
                // 只统计真实抽卡行：赠礼类记录以 gift_ 伪编码落库，不应计入 40 抽上限
                .notLikeRight(EfCharacterPoolRecord::getCharId, EfPoolRecordUtil.GIFT_CHAR_PREFIX);
        if (characterPoolRecordMapper.selectCount(beginnerWrapper) < BEGINNER_POOL_COMPLETE_COUNT) {
            poolTypes.add(BEGINNER_POOL_TYPE);
        }
        return poolTypes;
    }

    private final class CharacterRecords {
        private final String roleId;
        private final List<EfCharacterPoolRecord> rows = new ArrayList<>();
        private int gifts;
        private int skipped;

        CharacterRecords(String roleId) {
            this.roleId = roleId;
        }

        void append(EfCharacterPoolRecordResponseDTO page) {
            if (!isUsable(page)) {
                return;
            }
            for (EfCharacterPoolRecordDTO dto : page.getData().getList()) {
                if (EfPoolRecordUtil.isUnusableRecord(dto)) {
                    skipped++;
                    logUnusableRecord(roleId, page.getPoolType(), dto);
                    continue;
                }
                if (EfPoolRecordUtil.isGiftRecord(dto)) {
                    gifts++;
                }
                rows.add(convertToEntity(dto, roleId, page.getPoolType()));
            }
        }
    }

    /**
     * 查询指定角色的全部干员寻访记录
     *
     * @param roleId 终末地游戏内角色 UID
     * @return 寻访记录列表，无数据时返回空列表
     */
    public List<EfCharacterPoolRecord> listByRoleId(String roleId) {
        LambdaQueryWrapper<EfCharacterPoolRecord> queryWrapper = new LambdaQueryWrapper<>();
        queryWrapper.eq(EfCharacterPoolRecord::getRoleId, roleId);
        return characterPoolRecordMapper.selectList(queryWrapper);
    }

    /**
     * 请求终末地干员寻访记录接口
     *
     * @param u8Token  用于鉴权的 u8Token
     * @param poolType 卡池类型
     * @param seqId    分页序列 ID，为 null 时取最新一页
     * @return 接口响应，未取得有效响应时返回 null
     */
    private EfCharacterPoolRecordResponseDTO requestCharacterPoolRecordApi(String u8Token, String poolType, String seqId) {
        EfCharacterPoolRecordResponseDTO page = EfPoolRecordImport.request(CHARACTER_RECORD_API, u8Token,
                poolType, seqId, objectMapper, EfCharacterPoolRecordResponseDTO.class);
        if (page != null) {
            page.setPoolType(poolType);
        }
        return page;
    }

    /**
     * 判断响应是否包含可用的寻访记录
     *
     * @param response 接口响应
     * @return true=成功且有记录
     */
    private boolean isUsable(EfCharacterPoolRecordResponseDTO response) {
        return response != null
                && response.getCode() != null && response.getCode() == 0
                && response.getData() != null
                && response.getData().getList() != null
                && !response.getData().getList().isEmpty();
    }

    /**
     * 记录一条脏数据日志：既没有角色编码也没有记录类型，无法落库
     *
     * @param roleId   终末地游戏内角色 UID
     * @param poolType 卡池类型
     * @param dto      单条记录，可能为 null
     */
    private void logUnusableRecord(String roleId, String poolType, EfCharacterPoolRecordDTO dto) {
        LogUtil.warn(EfCharacterPoolRecordService.class,
                "roleId：{} 卡池类型 {} seqId：{} 既无角色编码也无记录类型，跳过该条记录",
                roleId, poolType, dto == null ? null : dto.getSeqId());
    }

    /**
     * 把单条寻访记录 DTO 转换为数据库实体
     *
     * <p>赠礼类记录没有 charId / charName，由 {@link EfPoolRecordUtil} 统一映射为
     * gift_ 前缀的伪角色编码与展示名，避免落库出现空值行。</p>
     *
     * @param dto      单条记录
     * @param roleId   终末地游戏内角色 UID
     * @param poolType 卡池类型
     * @return 数据库实体
     */
    private EfCharacterPoolRecord convertToEntity(EfCharacterPoolRecordDTO dto, String roleId, String poolType) {
        return new EfCharacterPoolRecord(
                idGenerator.nextId(),
                roleId,
                dto.getPoolId(),
                dto.getPoolName(),
                EfPoolRecordUtil.resolveCharId(dto),
                EfPoolRecordUtil.resolveCharName(dto),
                dto.getRarity(),
                dto.getIsFree(),
                dto.getIsNew(),
                dto.getGachaTs(),
                dto.getSeqId(),
                EfPoolRecordImport.LANG,
                poolType,
                EfPoolRecordImport.SERVER_ID
        );
    }
}
