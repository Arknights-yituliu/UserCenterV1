-- MySQL 8。先备份并暂停相关写入，选中目标数据库后分段执行。
-- 适用起点：绑定表含 profile_uid，明细表的 profile_id 已关联绑定表 id。
SHOW CREATE TABLE ak_account_binding_external;
SHOW CREATE TABLE ak_operator_state_manual;

ALTER TABLE ak_account_binding_external
    CHANGE COLUMN profile_uid subaccount_uid VARCHAR(32)
        CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT '酸橙云账号UID_自填后缀',
    DROP INDEX uk_owner_profile,
    ADD UNIQUE KEY uk_subaccount_uid (subaccount_uid);

ALTER TABLE ak_operator_state_manual
    ADD COLUMN subaccount_uid VARCHAR(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin
        NULL COMMENT '子账号UID' AFTER profile_id;

UPDATE ak_operator_state_manual AS m
JOIN ak_account_binding_external AS b ON b.id = m.profile_id
SET m.subaccount_uid = b.subaccount_uid;

-- 返回 0 才继续。若有未映射的明细，先补齐对应关系。
SELECT COUNT(*) AS unmapped_rows
FROM ak_operator_state_manual AS m
LEFT JOIN ak_account_binding_external AS b ON b.id = m.profile_id
WHERE b.id IS NULL OR NOT (m.subaccount_uid <=> b.subaccount_uid);

ALTER TABLE ak_operator_state_manual
    MODIFY COLUMN subaccount_uid VARCHAR(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin
        NOT NULL COMMENT '子账号UID',
    ADD UNIQUE KEY uk_subaccount_operator (subaccount_uid, operator_id);

-- 上述新约束建立成功后，才移除旧关联。任一步失败都应停止。
ALTER TABLE ak_operator_state_manual
    DROP FOREIGN KEY fk_manual_profile,
    DROP INDEX uk_profile_operator,
    DROP COLUMN profile_id;
