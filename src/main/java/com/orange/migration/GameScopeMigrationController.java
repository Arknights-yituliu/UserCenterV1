package com.orange.migration;

import com.orange.common.enums.ResultCode;
import com.orange.common.util.LogUtil;
import com.orange.common.util.Result;
import com.orange.migration.GameScopeMigration.Report;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.sql.DataSource;
import java.util.concurrent.atomic.AtomicBoolean;

/** 临时无鉴权入口。仅在隔离的维护实例启用，回写完成后移除。 */
@Hidden
@RestController
@ConditionalOnProperty(name = "tcl.migration.enabled", havingValue = "true")
public class GameScopeMigrationController {
    private final DataSource source;
    private final AtomicBoolean running = new AtomicBoolean();

    public GameScopeMigrationController(DataSource source) {
        this.source = source;
    }

    @PostMapping("/internal/migration/game-scopes")
    public Result<Report> apply() {
        if (!running.compareAndSet(false, true)) {
            return Result.error(ResultCode.SYSTEM_ERROR.getCode(), "本实例正在回写，请勿重复触发");
        }
        try {
            Report report = GameScopeMigration.run(source, true);
            if (report.errors() != 0) {
                return Result.error(ResultCode.PARAM_VALID_ERROR.getCode(), "存量数据校验失败，未回写", report);
            }
            LogUtil.info(getClass(), "游戏权限回写完成，变更 {} 行", report.changes());
            return Result.success(report);
        } catch (RuntimeException ex) {
            // 数据库异常可能包含连接信息和参数，只记录异常类型。
            LogUtil.error(getClass(), "游戏权限回写异常，类型 {}", ex.getClass().getSimpleName());
            return Result.error(ResultCode.SYSTEM_ERROR.getCode(), "回写异常，请核对数据库事务状态");
        } finally {
            running.set(false);
        }
    }
}
