-- MySQL | ak_operator_state_custom
-- 仅在已核对目标库、停写和完成备份后执行。DDL 会隐式提交。
SET NAMES utf8mb4 COLLATE utf8mb4_bin;
SELECT DATABASE() AS target_database;

-- 目标表应已存在。追加到表尾，无需回填，不改历史练度和更新时间。
-- 在同一连接中整段执行。已存在时不覆盖。列定义与下方预期不符时暂停发布。
-- 预期 `favor_percent` TINYINT UNSIGNED NULL DEFAULT 0 COMMENT '干员信赖百分比'
SET @tcl_ddl = IF(
    EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'ak_operator_state_custom'
          AND COLUMN_NAME = 'favor_percent'
    ),
    'SELECT ''ak_operator_state_custom.favor_percent already exists'' AS result',
    'ALTER TABLE `ak_operator_state_custom` ADD COLUMN `favor_percent` TINYINT UNSIGNED NULL DEFAULT 0 COMMENT ''干员信赖百分比'''
);
PREPARE tcl_add_column FROM @tcl_ddl;
EXECUTE tcl_add_column;
DEALLOCATE PREPARE tcl_add_column;
SET @tcl_ddl = NULL;

SELECT TABLE_SCHEMA, TABLE_NAME, COLUMN_NAME, COLUMN_TYPE, IS_NULLABLE, COLUMN_DEFAULT, COLLATION_NAME
FROM information_schema.COLUMNS
WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'ak_operator_state_custom'
  AND COLUMN_NAME = 'favor_percent';
