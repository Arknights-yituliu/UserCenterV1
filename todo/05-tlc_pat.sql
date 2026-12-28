-- MySQL | tlc_pat | 05
-- 只读，权限回写前后各执行一次。legacy_rows 在回写后应为 0。
-- 不输出逐行数据。完整校验以迁移工具为准，命中行数不等于待更新行数。
-- 回写由临时接口或离线工具在同一事务内统一执行，二选一，禁止拆开提交。
-- 以下是工具按主键绑定参数的写入模板，仅供核对。
-- UPDATE tlc_pat SET scope=? WHERE id=?;
-- UPDATE tlc_pat SET scope=?, payload=? WHERE id=?;
-- 需从原始单项权限推断 game_code，保留原有扩展字段，核对过期和重复记录。

SELECT DATABASE() AS target_database;
SELECT COUNT(*) AS total_rows,
       COUNT(CASE WHEN `scope` REGEXP
           '(^|,)[[:space:]]*(arknights|endfield|ak|ef)-data[.](read|write)[[:space:]]*(,|$)'
           THEN 1 END) AS legacy_rows,
       COUNT(CASE WHEN expire_time <= CURRENT_TIMESTAMP THEN 1 END) AS expired_rows,
       COUNT(CASE WHEN payload IS NOT NULL AND JSON_VALID(payload) = 0 THEN 1 END) AS invalid_json_rows
FROM `tlc_pat`;
