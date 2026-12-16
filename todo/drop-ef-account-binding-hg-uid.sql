-- 仅用于仍有 hg_uid 列的旧库。先备份，完成绑定回填，待所有后端实例升级后再执行一次。
-- MySQL DDL 会隐式提交，删除列后无法通过 ROLLBACK 恢复。
ALTER TABLE `ef_account_binding` DROP COLUMN `hg_uid`;
