-- 终末地服 1 绑定回填，MySQL 8。只在目标库手工运行，使用支持 DELIMITER 的客户端。
-- 先备份 ef_account_binding，暂停玩家上传、备注修改及寻访任务，确认当前库后用独立连接执行。
-- 文件末尾 CALL(FALSE) 仅预览。检查后改为 CALL(TRUE) 整份重跑，成功后再部署精确匹配服号的后端。
-- 需要 CREATE ROUTINE / EXECUTE / ALTER ROUTINE / CREATE TEMPORARY TABLES 及相应读写权限。
-- 不创建业务列，不改玩家快照或寻访明细。支持尚无 note 的旧表，备注功能上线前仍需单独确认列已存在。
SET NAMES utf8mb4 COLLATE utf8mb4_bin;

DROP PROCEDURE IF EXISTS tcl_backfill_ef_binding_server1;
DELIMITER $$
CREATE PROCEDURE tcl_backfill_ef_binding_server1(IN apply_changes BOOLEAN)
SQL SECURITY INVOKER
BEGIN
    DECLARE has_note BOOLEAN;
    DECLARE affected, merged, moved, filled, named, before_count, before_players, before_pools BIGINT DEFAULT 0;
    DECLARE EXIT HANDLER FOR SQLEXCEPTION
    BEGIN
        ROLLBACK;
        DROP TEMPORARY TABLE IF EXISTS tcl_ef_pool_pairs;
        RESIGNAL;
    END;

    IF NOT EXISTS (SELECT 1 FROM information_schema.tables
                   WHERE table_schema = DATABASE() AND table_name = 'ef_account_binding' AND engine = 'InnoDB') THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '请确认目标库中 ef_account_binding 存在且使用 InnoDB';
    END IF;

    SELECT EXISTS(SELECT 1 FROM information_schema.columns
                  WHERE table_schema = DATABASE() AND table_name = 'ef_account_binding'
                    AND column_name = 'note') INTO has_note;

    CREATE TEMPORARY TABLE tcl_ef_pool_pairs (
        old_id BIGINT NOT NULL PRIMARY KEY,
        target_id BIGINT NULL,
        conflict VARCHAR(120) NULL
    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_bin;

    START TRANSACTION;
    -- 以用户和区分大小写的角色 ID 定位。仅处理本人已导入的寻访，不迁移空服玩家数据。
    INSERT INTO tcl_ef_pool_pairs (old_id, target_id, conflict)
    SELECT s.id, t.id,
           CASE
               WHEN s.player_data_imported <> 0 THEN '空服绑定同时存在玩家数据，须核对其归属'
               WHEN s.hg_uid <> '' AND t.hg_uid <> '' AND BINARY s.hg_uid <> BINARY t.hg_uid
                   THEN '鹰角 UID 不一致'
               WHEN s.source <> '' AND t.source <> '' AND BINARY s.source <> BINARY t.source
                   THEN '绑定来源不一致'
               WHEN s.server_type <> '' AND t.server_type <> '' AND BINARY s.server_type <> BINARY t.server_type
                   THEN '服务器类型不一致'
               WHEN s.server_name <> '' AND t.server_name <> '' AND BINARY s.server_name <> BINARY t.server_name
                   THEN '服务器名称不一致'
           END
    FROM ef_account_binding s
    LEFT JOIN ef_account_binding t ON t.owner_uid = s.owner_uid AND t.role_id = s.role_id AND t.server_id = '1'
    WHERE s.owner_uid > 0 AND s.server_id = '' AND s.pool_record_imported = 1
    FOR UPDATE;

    IF has_note THEN
        UPDATE tcl_ef_pool_pairs p
        JOIN ef_account_binding s ON s.id = p.old_id
        JOIN ef_account_binding t ON t.id = p.target_id
        SET p.conflict = '两条绑定的备注不同'
        WHERE p.conflict IS NULL AND LENGTH(s.note) > 0 AND LENGTH(t.note) > 0
          AND BINARY s.note <> BINARY t.note;
    END IF;

    SELECT COUNT(*), COUNT(target_id) INTO affected, merged FROM tcl_ef_pool_pairs;
    SELECT DATABASE() AS target_database, has_note AS note_column_exists,
           affected - merged AS to_move, merged AS to_merge,
           (SELECT COUNT(*) FROM tcl_ef_pool_pairs WHERE conflict IS NOT NULL) AS conflicts;
    SELECT old_id, target_id, conflict FROM tcl_ef_pool_pairs WHERE conflict IS NOT NULL ORDER BY old_id;
    -- 已有非空值保留，单独列出和默认值不一致的记录供核对。
    SELECT id, server_id, server_type, server_name, source
    FROM ef_account_binding
    WHERE owner_uid > 0 AND (server_id = '1' OR (server_id = '' AND pool_record_imported = 1))
      AND (server_type NOT IN ('', 'domestic') OR server_name NOT IN ('', 'China') OR source NOT IN ('', 'skland'));

    IF EXISTS (SELECT 1 FROM tcl_ef_pool_pairs WHERE conflict IS NOT NULL) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '存在冲突，已停止回填。请先核对上方记录。';
    END IF;

    SELECT COUNT(*), COALESCE(SUM(player_data_imported), 0)
    INTO before_count, before_players FROM ef_account_binding WHERE owner_uid > 0;
    SELECT COUNT(DISTINCT owner_uid, role_id) INTO before_pools FROM ef_account_binding
    WHERE owner_uid > 0 AND server_id IN ('', '1') AND pool_record_imported = 1;

    -- 先合并到已有服 1 的行。保留该行 ID、玩家导入标记，昵称取最近一次非空值。
    IF has_note THEN
        UPDATE ef_account_binding t
        JOIN tcl_ef_pool_pairs p ON p.target_id = t.id
        JOIN ef_account_binding s ON s.id = p.old_id
        SET t.note = s.note, t.update_time = t.update_time
        WHERE (t.note IS NULL OR LENGTH(t.note) = 0) AND LENGTH(s.note) > 0;
    END IF;

    UPDATE ef_account_binding t
    JOIN tcl_ef_pool_pairs p ON p.target_id = t.id
    JOIN ef_account_binding s ON s.id = p.old_id
    SET t.nick_name = CASE WHEN TRIM(s.nick_name) <> ''
                                AND (TRIM(t.nick_name) = '' OR s.update_time > t.update_time)
                           THEN s.nick_name ELSE t.nick_name END,
        t.hg_uid = COALESCE(NULLIF(t.hg_uid, ''), s.hg_uid, ''),
        t.source = COALESCE(NULLIF(t.source, ''), s.source, ''),
        t.server_type = COALESCE(NULLIF(t.server_type, ''), s.server_type, ''),
        t.server_name = COALESCE(NULLIF(t.server_name, ''), s.server_name, ''),
        t.pool_record_imported = 1,
        t.create_time = LEAST(t.create_time, s.create_time),
        t.update_time = GREATEST(t.update_time, s.update_time);

    DELETE s FROM ef_account_binding s
    JOIN tcl_ef_pool_pairs p ON p.old_id = s.id
    JOIN ef_account_binding t ON t.id = p.target_id
    WHERE t.pool_record_imported = 1 AND s.player_data_imported = 0;

    UPDATE ef_account_binding b JOIN tcl_ef_pool_pairs p ON p.old_id = b.id
    SET b.server_id = '1', b.update_time = b.update_time WHERE p.target_id IS NULL;
    SET moved = ROW_COUNT();

    -- 包括原本只有玩家数据的服 1 绑定。不要让 ON UPDATE 改变导入时间。
    UPDATE ef_account_binding
    SET server_type = COALESCE(NULLIF(server_type, ''), 'domestic'),
        server_name = COALESCE(NULLIF(server_name, ''), 'China'),
        source = COALESCE(NULLIF(source, ''), 'skland'),
        update_time = update_time
    WHERE owner_uid > 0 AND server_id = '1'
      AND (NULLIF(server_type, '') IS NULL OR NULLIF(server_name, '') IS NULL OR NULLIF(source, '') IS NULL);
    SET filled = ROW_COUNT();

    -- 只从本人已导入的同服快照补昵称。无效 JSON、无名称和超长名称跳过。
    UPDATE ef_account_binding b
    JOIN ef_player_data d ON d.role_id = b.role_id AND d.server_id = b.server_id
    SET b.nick_name = JSON_UNQUOTE(JSON_EXTRACT(d.player_data, '$.base.name')), b.update_time = b.update_time
    WHERE b.owner_uid > 0 AND b.server_id = '1' AND b.player_data_imported = 1 AND TRIM(b.nick_name) = ''
      AND CASE WHEN JSON_VALID(d.player_data) THEN
          JSON_TYPE(JSON_EXTRACT(d.player_data, '$.base.name')) = 'STRING'
          AND CHAR_LENGTH(JSON_UNQUOTE(JSON_EXTRACT(d.player_data, '$.base.name'))) BETWEEN 1 AND 64
          AND TRIM(JSON_UNQUOTE(JSON_EXTRACT(d.player_data, '$.base.name'))) <> ''
          ELSE FALSE END;
    SET named = ROW_COUNT();

    IF moved + merged <> affected
        OR EXISTS (SELECT 1 FROM ef_account_binding WHERE owner_uid > 0 AND server_id = '' AND pool_record_imported = 1)
        OR EXISTS (SELECT 1 FROM ef_account_binding WHERE owner_uid > 0 AND server_id = '1'
                   AND (NULLIF(server_type, '') IS NULL OR NULLIF(server_name, '') IS NULL OR NULLIF(source, '') IS NULL))
        OR (SELECT COUNT(*) FROM ef_account_binding WHERE owner_uid > 0) <> before_count - merged
        OR (SELECT COALESCE(SUM(player_data_imported), 0) FROM ef_account_binding WHERE owner_uid > 0) <> before_players
        OR (SELECT COUNT(*) FROM ef_account_binding WHERE owner_uid > 0 AND server_id = '1'
            AND pool_record_imported = 1) <> before_pools THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '绑定数量、导入标记或展示字段校验失败，已回滚';
    END IF;

    IF apply_changes THEN
        COMMIT;
    ELSE
        ROLLBACK;
    END IF;
    DROP TEMPORARY TABLE tcl_ef_pool_pairs;
    SELECT IF(apply_changes, 'COMMITTED', 'PREVIEW_ROLLED_BACK') AS result,
           moved AS moved_rows, merged AS merged_rows, filled AS profile_rows, named AS nickname_rows;
END$$
DELIMITER ;

CALL tcl_backfill_ef_binding_server1(FALSE);
DROP PROCEDURE tcl_backfill_ef_binding_server1;
