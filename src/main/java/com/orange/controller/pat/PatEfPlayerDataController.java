package com.orange.controller.pat;

import com.orange.common.context.PatContext;
import com.orange.common.context.UserContext;
import com.orange.common.enums.OAuthScope;
import com.orange.common.util.PatGameTarget;
import com.orange.common.util.Result;
import com.orange.controller.GameDataResponse;
import com.orange.entity.dto.efplayer.EfPlayerDataSaveRequest;
import com.orange.entity.vo.efplayer.EfAccountVO;
import com.orange.entity.vo.efplayer.EfPlayerDataSaveResultVO;
import com.orange.entity.vo.efplayer.EfPlayerDataVO;
import com.orange.service.EfPlayerDataService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * PAT 终末地玩家数据接口。
 *
 * <p>指定了档案的 PAT 只读授权角色与服务器。未指定时只读当前游戏最新档案。</p>
 *
 * @author UserCenter
 */
@Tag(name = "PAT 终末地玩家数据接口")
@RestController
@RequestMapping("/pat/ef-accounts")
public class PatEfPlayerDataController {

    private final EfPlayerDataService efPlayerDataService;

    public PatEfPlayerDataController(EfPlayerDataService efPlayerDataService) {
        this.efPlayerDataService = efPlayerDataService;
    }

    @Operation(summary = "查询已绑定的终末地角色列表（PAT）")
    @GetMapping
    public Result<List<EfAccountVO>> listAccounts() {
        UserContext.requireScope(OAuthScope.GAMA_DATA_READ);
        var target = PatGameTarget.forRead(PatContext.require().getPayload(), PatGameTarget.EF);
        var accounts = efPlayerDataService.listBoundAccounts(UserContext.requireUid());
        if (target == null) return Result.success(accounts);
        return Result.success(accounts.stream().filter(account -> target.matches(account.getRoleId(), account.getServerId())).toList());
    }

    /**
     * 读取 PAT 指定角色的玩家数据，响应结构与 OAuth 版一致。
     *
     * <p>角色和服务器须成对传入，或同时省略以读取授权目标。
     * 已选择的目标无效时直接返回错误，不回退到其它角色。</p>
     *
     * @return 玩家数据，绑定存在但数据行缺失时为 null
     */
    @Operation(summary = "读取 PAT 对应角色的终末地玩家数据（PAT）")
    @GetMapping("/player-data")
    public ResponseEntity<Result<EfPlayerDataVO>> getPlayerData(
            @RequestParam(value = "roleId", required = false) String roleId,
            @RequestParam(value = "serverId", required = false) String serverId) {
        UserContext.requireScope(OAuthScope.GAMA_DATA_READ);
        var target = PatGameTarget.forRead(PatContext.require().getPayload(), PatGameTarget.EF);
        if (target != null) {
            target.checkRequest(roleId, serverId);
            roleId = target.gameUid();
            serverId = target.qualifier();
        }
        return GameDataResponse.ok(efPlayerDataService.getPlayerData(
                UserContext.requireUid(), roleId, serverId));
    }

    /**
     * 保存终末地玩家数据，与 OAuth 上传接口共用请求体、响应及保存逻辑。
     *
     * <p>目标角色取自请求体 roleId + serverId，单档案 PAT 必须与原绑定匹配。
     * 新旧 PAT 均须具备游戏写权限，用户身份始终取自认证上下文。</p>
     *
     * @param request 保存参数
     * @return 本次写入的角色标识与保存时间
     */
    @Operation(summary = "保存终末地玩家数据（PAT）")
    @PostMapping("/player-data/save")
    public Result<EfPlayerDataSaveResultVO> savePlayerData(@Valid @RequestBody EfPlayerDataSaveRequest request) {
        UserContext.requireScope(OAuthScope.GAMA_DATA_WRITE);
        var target = PatGameTarget.require(PatContext.require().getPayload(), PatGameTarget.EF);
        target.requireMatch(request.getRoleId(), request.getServerId());
        return Result.success(efPlayerDataService.savePlayerData(UserContext.requireUid(), request));
    }
}
