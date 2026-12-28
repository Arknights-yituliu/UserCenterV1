-- MySQL | oauth_user_scope | 04
-- 只读，权限回写前后各执行一次。legacy_rows 在回写后应为 0。
-- 不输出逐行数据。完整校验以迁移工具为准，命中行数不等于待更新行数。
-- 回写由临时接口或离线工具在同一事务内统一执行，二选一，禁止拆开提交。
-- 以下是工具按主键绑定参数的写入模板，仅供核对。
-- UPDATE oauth_user_scope SET scopes=? WHERE id=?;

SELECT DATABASE() AS target_database;
SELECT COUNT(*) AS total_rows,
       COUNT(CASE WHEN `scopes` REGEXP
           '(^|,)[[:space:]]*(arknights|endfield|ak|ef)-data[.](read|write)[[:space:]]*(,|$)'
           THEN 1 END) AS legacy_rows
FROM `oauth_user_scope`;
