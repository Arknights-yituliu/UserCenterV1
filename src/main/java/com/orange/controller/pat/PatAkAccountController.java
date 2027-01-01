package com.orange.controller.pat;

import com.orange.common.context.PatContext;
import com.orange.common.context.UserContext;
import com.orange.common.enums.OAuthScope;
import com.orange.common.util.PatGameTarget;
import com.orange.common.util.Result;
import com.orange.controller.GameDataResponse;
import com.orange.entity.dto.akoperator.OperatorSaveRequest;
import com.orange.entity.vo.akoperator.AkAccountVO;
import com.orange.entity.vo.akoperator.OperatorListVO;
import com.orange.entity.vo.akoperator.OperatorSaveResultVO;
import com.orange.service.AkAccountService;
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
 * 使用个人访问令牌（PAT）查询明日方舟账号，以及读取和上传干员数据。
 *
 * <p>{@link com.orange.interceptor.PatAuthInterceptor} 验证令牌后，将用户中心 UID 和授权范围写入
 * {@link UserContext}，并将包含令牌前缀标记和 payload 的主体写入 {@link PatContext}。
 * 控制器从这些上下文获取身份与授权信息，再根据接口用途确定目标数据。</p>
 *
 * <p>读取和上传分别复用 OAuth 对应接口的数据结构和 {@link AkAccountService} 的业务逻辑。</p>
 *
 * @author UserCenter
 */
@Tag(name = "PAT 明日方舟账号与干员数据接口")
@RestController
@RequestMapping("/pat/ak-accounts")
public class PatAkAccountController {

    private final AkAccountService akAccountService;

    public PatAkAccountController(AkAccountService akAccountService) {
        this.akAccountService = akAccountService;
    }

    @Operation(summary = "查询已绑定的游戏账号列表（PAT）")
    @GetMapping
    public Result<List<AkAccountVO>> listAccounts() {
        UserContext.requireScope(OAuthScope.GAMA_DATA_READ);
        PatGameTarget target = PatGameTarget.forRead(PatContext.require().getPayload(), PatGameTarget.AK);
        List<AkAccountVO> accounts = akAccountService.listBoundAccounts(UserContext.requireUid());
        if (target == null) return Result.success(accounts);
        return Result.success(accounts.stream().filter(account -> target.matches(account.getAkUid(), account.getSource())).toList());
    }

    /**
     * 读取目标账号或个人存档的全部已持有干员。PAT 须具备 {@code gama-data.read} 或 all。
     *
     * 省略参数时读取指定档案或当前游戏最新档案。显式参数必须与本次目标匹配。
     *
     * @param akUid 账号 UID 或完整存档 UID，可与 source 一起省略
     * @param source 数据来源，可与 akUid 一起省略
     * @return 与 OAuth 读取接口结构相同的结果，包含目标条目 UID 和已持有干员列表。
     *         条目存在但没有已持有干员时，列表为空
     */
    @Operation(summary = "读取 PAT 对应用户的游戏账号干员数据（PAT）")
    @GetMapping("/operators")
    public ResponseEntity<Result<OperatorListVO>> listOperators(
            @RequestParam(value = "akUid", required = false) String akUid,
            @RequestParam(value = "source", required = false) String source) {
        UserContext.requireScope(OAuthScope.GAMA_DATA_READ);
        PatGameTarget target = PatGameTarget.forRead(PatContext.require().getPayload(), PatGameTarget.AK);
        if (target != null) {
            target.checkRequest(akUid, source);
            akUid = target.gameUid();
            source = target.qualifier();
        }
        return GameDataResponse.ok(akAccountService.listOperators(
                UserContext.requireUid(), akUid, source));
    }

    /**
     * 按来源保存干员。PAT 须具备 {@code gama-data.write} 或 all。
     *
     * <p>{@code source} 为 skland 时以 {@code playerInfo.akUid} 为目标，其他来源以
     * {@code subaccountInfo.subaccountUid} 定位 PAT 用户本人的已有存档。</p>
     *
     * @param request 与 OAuth 上传接口共用的保存请求
     * @return 干员记录的新增、更新与未变更数量，三项之和等于本次提交的干员记录数
     */
    @Operation(summary = "按来源保存干员数据（PAT）")
    @PostMapping("/operators/save")
    public Result<OperatorSaveResultVO> saveOperators(@Valid @RequestBody OperatorSaveRequest request) {
        UserContext.requireScope(OAuthScope.GAMA_DATA_WRITE);
        PatGameTarget target = PatGameTarget.require(PatContext.require().getPayload(), PatGameTarget.AK);
        String actualUid = request.isSklandUpload() ? request.getPlayerInfo().getAkUid()
                : request.getSubaccountInfo().getSubaccountUid();
        target.requireMatch(actualUid, request.getSource());
        return Result.success(akAccountService.saveOperators(UserContext.requireUid(), request));
    }
}
