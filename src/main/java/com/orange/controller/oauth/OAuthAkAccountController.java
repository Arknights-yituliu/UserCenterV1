package com.orange.controller.oauth;

import com.orange.common.context.UserContext;
import com.orange.common.enums.OAuthScope;
import com.orange.common.enums.ResultCode;
import com.orange.common.exception.BusinessException;
import com.orange.common.util.Result;
import com.orange.entity.dto.akoperator.AkDefaultSourceRequest;
import com.orange.entity.dto.akoperator.AkProfileCreateRequest;
import com.orange.entity.dto.akoperator.OperatorStateCustomSaveRequest;
import com.orange.entity.dto.akoperator.OperatorSaveRequest;
import com.orange.entity.vo.akoperator.AkAccountVO;
import com.orange.entity.vo.akoperator.AkProfileCreateResultVO;
import com.orange.entity.vo.akoperator.ItemListVO;
import com.orange.entity.vo.akoperator.OperatorListVO;
import com.orange.entity.vo.akoperator.OperatorSaveResultVO;
import com.orange.service.AkAccountService;
import com.orange.service.AkOperatorStateCustomService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** OAuth 授权访问的游戏账号与干员数据接口。 */
@Tag(name = "OAuth 游戏账号与干员数据接口")
@RestController
@RequestMapping("/oauth2/ak-accounts")
public class OAuthAkAccountController {

    /** 干员全量读取响应只允许私人缓存，且每次都必须回源校验。 */
    private static final String OPERATOR_CACHE_CONTROL = "private, no-cache";

    private final AkAccountService akAccountService;

    private final AkOperatorStateCustomService akOperatorStateCustomService;

    /**
     * 构造器注入服务
     *
     * @param akAccountService        游戏账号与干员数据服务
     * @param akOperatorStateCustomService 个人存档干员数据服务
     */
    public OAuthAkAccountController(AkAccountService akAccountService,
                                    AkOperatorStateCustomService akOperatorStateCustomService) {
        this.akAccountService = akAccountService;
        this.akOperatorStateCustomService = akOperatorStateCustomService;
    }

    /**
     * 查询当前 OAuth 用户在当前 OAuth 客户端下已绑定的游戏账号。
     *
     * @return 已绑定游戏账号列表
     */
    @Operation(summary = "查询已绑定的游戏账号列表（OAuth）")
    @GetMapping
    public Result<List<AkAccountVO>> listAccounts() {
        UserContext.requireScope(OAuthScope.AK_DATA_READ);
        return Result.success(akAccountService.listBoundAccounts(UserContext.requireUid()));
    }

    /**
     * 按指定账号或个人存档全量读取干员数据。
     *
     * @param akUid  必填，森空岛来源传游戏账号 UID，个人存档传完整存档 UID
     * @param source 必填，{@code custom} 表示个人存档，{@code skland} 表示森空岛自动导入
     * @return 干员全量数据
     */
    @Operation(summary = "全量读取干员数据（OAuth）")
    @GetMapping("/operators")
    public ResponseEntity<Result<OperatorListVO>> listOperators(
            @RequestParam("akUid") String akUid,
            @RequestParam("source") String source) {
        UserContext.requireScope(OAuthScope.AK_DATA_READ);
        if (!StringUtils.hasText(akUid)) {
            throw new BusinessException(ResultCode.PARAM_VALID_ERROR, "akUid 不能为空");
        }
        if (!StringUtils.hasText(source)) {
            throw new BusinessException(ResultCode.PARAM_VALID_ERROR, "source 不能为空");
        }
        OperatorListVO data = akAccountService.listOperators(UserContext.requireUid(), akUid, source);
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, OPERATOR_CACHE_CONTROL)
                .body(Result.success(data));
    }

    /**
     * 设置当前 OAuth 用户的默认数据来源，供账号列表优先展示。
     *
     * @param request 设置参数（source + 对应来源的 akUid）
     * @return 操作结果
     */
    @Operation(summary = "设置默认展示的数据来源（OAuth）")
    @PostMapping("/default/update")
    public Result<Void> setDefaultSource(@Valid @RequestBody AkDefaultSourceRequest request) {
        UserContext.requireScope(OAuthScope.AK_DATA_WRITE);
        akAccountService.setDefaultSource(UserContext.requireUid(), request.getAkUid(), request.getSource());
        return Result.success();
    }

    /**
     * 解除当前 OAuth 用户与森空岛游戏账号的绑定
     *
     * <p>只解除绑定关系并清除指向该账号的默认偏好；角色信息、干员数据与物品存量按
     * ak_uid 共享，不随解绑删除，其他绑定用户与后续重新导入不受影响。</p>
     *
     * @param akUid 游戏账号 UID，必须是当前令牌用户已绑定的账号
     * @return 操作结果
     */
    @Operation(summary = "解除游戏账号绑定（OAuth）")
    @DeleteMapping
    public Result<Void> unbindAccount(@RequestParam("akUid") String akUid) {
        UserContext.requireScope(OAuthScope.AK_DATA_WRITE);
        akAccountService.unbindAccount(UserContext.requireUid(), akUid);
        return Result.success();
    }

    /**
     * 全量读取游戏账号物品存量：返回该账号最近一次上报的完整物品快照。
     *
     * @param akUid 游戏账号 UID，必须是当前用户已绑定的账号
     * @return 物品全量数据与最近上传时间
     */
    @Operation(summary = "全量读取物品存量（OAuth）")
    @GetMapping("/items")
    public ResponseEntity<Result<ItemListVO>> listItems(@RequestParam("akUid") String akUid) {
        UserContext.requireScope(OAuthScope.AK_DATA_READ);
        ItemListVO data = akAccountService.listItems(UserContext.requireUid(), akUid);
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, OPERATOR_CACHE_CONTROL)
                .body(Result.success(data));
    }

    /**
     * 批量保存某游戏账号的角色信息与干员数据，目标账号取自请求体 playerInfo.akUid。
     *
     * @param request 保存参数
     * @return 新增、更新与未变更数量
     */
    @Operation(summary = "批量保存角色信息与干员数据（OAuth）")
    @PostMapping("/operators/save")
    public Result<OperatorSaveResultVO> saveOperators(@Valid @RequestBody OperatorSaveRequest request) {
        UserContext.requireScope(OAuthScope.AK_DATA_WRITE);
        return Result.success(akAccountService.saveOperators(UserContext.requireUid(), request));
    }

    /**
     * 保存当前 OAuth 用户个人存档的干员数据。
     *
     * @param request 保存参数（非空干员数组）
     * @return 新增/更新/未变更条数统计
     */
    @Operation(summary = "保存个人存档的干员数据（OAuth）")
    @PostMapping("/custom-operators/save")
    public Result<OperatorSaveResultVO> saveCustomOperators(@Valid @RequestBody OperatorStateCustomSaveRequest request) {
        UserContext.requireScope(OAuthScope.AK_DATA_WRITE);
        return Result.success(akOperatorStateCustomService.saveCustomOperators(UserContext.requireUid(), request));
    }

    @Operation(summary = "创建或获取个人存档")
    @PostMapping("/profiles")
    public Result<AkProfileCreateResultVO> createProfile(@Valid @RequestBody AkProfileCreateRequest request) {
        UserContext.requireScope(OAuthScope.AK_DATA_WRITE);
        return Result.success(akOperatorStateCustomService.createProfile(
                UserContext.requireUid(), request.subaccountUid(), request.source(), request.note()));
    }

    @Operation(summary = "删除个人存档及其干员明细")
    @DeleteMapping("/profiles")
    public Result<Void> deleteProfile(@RequestParam(value = "subaccountUid", required = false) String subaccountUid) {
        UserContext.requireScope(OAuthScope.AK_DATA_WRITE);
        akOperatorStateCustomService.deleteProfile(UserContext.requireUid(), subaccountUid);
        return Result.success();
    }
}
