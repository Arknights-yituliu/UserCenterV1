package com.orange.controller.pat;

import com.orange.common.context.PatContext;
import com.orange.common.context.UserContext;
import com.orange.common.enums.AkAccountSource;
import com.orange.common.enums.OAuthScope;
import com.orange.common.util.PatPayloadUtil;
import com.orange.common.util.Result;
import com.orange.entity.dto.akoperator.OperatorSaveRequest;
import com.orange.entity.dto.pat.PatPayload;
import com.orange.entity.vo.akoperator.OperatorListVO;
import com.orange.entity.vo.akoperator.OperatorSaveResultVO;
import com.orange.service.AkAccountService;
import com.orange.service.PatPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * PAT 干员数据接口，路径 {@code /pat/**}。
 *
 * <p>凭证由 {@link com.orange.interceptor.PatAuthInterceptor} 解析。读取时，
 * 目标账号由令牌决定。新令牌用 payload 的 {@code game_uid} 定位账号或手动存档，
 * 业务层核对对应绑定关系。无前缀的旧令牌按「默认来源 →
 * 最近变更」取数，与 OAuth 版不传 {@code akUid} 一致。</p>
 *
 * <p>响应体与 {@code /oauth2/ak-accounts/operators} 完全一致，共用
 * {@link AkAccountService#listOperators(Long, String, String)}，不另立一套取数逻辑。</p>
 *
 * <p>上传与 OAuth 版共用请求体和保存服务，目标账号取自 {@code playerInfo.akUid}，
 * 用户身份始终取自 PAT，首次上传由保存服务建立绑定。</p>
 *
 * @author UserCenter
 */
@Tag(name = "PAT 干员数据接口")
@RestController
@RequestMapping("/pat/ak-accounts")
public class PatAkAccountController {

    /** 干员全量读取响应只允许私人缓存，且每次都必须回源校验。 */
    private static final String OPERATOR_CACHE_CONTROL = "private, no-cache";

    private final AkAccountService akAccountService;

    /**
     * 构造器注入服务
     *
     * @param akAccountService 游戏账号与干员数据服务
     */
    public PatAkAccountController(AkAccountService akAccountService) {
        this.akAccountService = akAccountService;
    }

    /**
     * 读取干员数据：账号来源按令牌是否有 {@code tlc_pat_} 前缀分流
     *
     * <p>带前缀的新令牌取 payload 的 {@code game_uid}。{@code source=manual}
     * 时读取手动存档，否则读取森空岛账号。读取前校验对应绑定关系。</p>
     *
     * <p>无前缀的旧令牌（迁移进 {@code tlc_pat} 的存量令牌，没有 payload 约定）：不指定账号，
     * 交给业务层按「用户默认来源 → 最近变更」选择，与 OAuth 版不传 {@code akUid} 完全一致。</p>
     *
     * <p>接口不声明任何查询参数：账号完全由 PAT 决定，调用方多传的参数由框架忽略、
     * 不参与取数。因此不要依赖请求参数指定账号。</p>
     *
     * @return 干员全量数据，与 OAuth 版同结构
     */
    @Operation(summary = "读取 PAT 对应用户的游戏账号干员数据（PAT）")
    @GetMapping("/operators")
    public ResponseEntity<Result<OperatorListVO>> listOperators() {
        UserContext.requireScope(OAuthScope.AK_DATA_READ);
        String targetAkUid = null;
        String source = null;
        PatPrincipal principal = PatContext.require();
        if (principal.isPrefixed()) {
            PatPayload payload = principal.getPayload();
            targetAkUid = PatPayloadUtil.requireGameUid(payload);
            source = (AkAccountSource.MANUAL.matches(payload.getSource())
                    ? AkAccountSource.MANUAL : AkAccountSource.SKLAND).getValue();
        }
        OperatorListVO data = akAccountService.listOperators(
                UserContext.requireUid(), targetAkUid, source);
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, OPERATOR_CACHE_CONTROL)
                .body(Result.success(data));
    }

    /**
     * 批量保存角色信息与干员数据，与 OAuth 上传接口保持相同的请求及保存语义。
     *
     * <p>目标账号取自请求体 {@code playerInfo.akUid}，不使用读取接口的 payload 选账号规则。
     * 新旧 PAT 均须具备写权限，用户身份不可通过请求参数或请求体覆盖。</p>
     *
     * @param request 保存参数
     * @return 新增、更新与未变更数量
     */
    @Operation(summary = "批量保存角色信息与干员数据（PAT）")
    @PostMapping("/operators/save")
    public Result<OperatorSaveResultVO> saveOperators(@Valid @RequestBody OperatorSaveRequest request) {
        UserContext.requireScope(OAuthScope.AK_DATA_WRITE);
        return Result.success(akAccountService.saveOperators(UserContext.requireUid(), request));
    }
}
