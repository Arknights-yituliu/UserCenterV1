-- 仅供缺少 note 列的旧库使用。在绑定回填和后端升级前执行一次，已有档案的备注默认为 NULL。
ALTER TABLE `ef_account_binding`
    ADD COLUMN `note` VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin
    NULL DEFAULT NULL COMMENT '当前用户的角色档案备注，导入时保留' AFTER `nick_name`;
