package com.orange.controller.pat;

import com.orange.common.context.PatContext;
import com.orange.common.context.UserContext;
import com.orange.common.enums.AkAccountSource;
import com.orange.common.enums.OAuthScope;
import com.orange.common.enums.ResultCode;
import com.orange.common.exception.BusinessException;
import com.orange.common.util.PatPayloadUtil;
import com.orange.common.util.Result;
import com.orange.entity.dto.akoperator.OperatorSaveRequest;
import com.orange.entity.dto.pat.PatPayload;
import com.orange.entity.vo.akoperator.AkAccountVO;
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

    /** {@code private} 仅允许私人缓存，{@code no-cache} 要求复用缓存前向服务端重新验证。 */
    private static final String CACHE_CONTROL = "private, no-cache";

    private final AkAccountService akAccountService;
    private final AkOperatorStateCustomService customOperatorService;

    public PatAkAccountController(AkAccountService akAccountService,
                                  AkOperatorStateCustomService customOperatorService) {
        this.akAccountService = akAccountService;
        this.customOperatorService = customOperatorService;
    }

    @Operation(summary = "查询已绑定的游戏账号列表（PAT）")
    @GetMapping
    public Result<List<AkAccountVO>> listAccounts() {
        UserContext.requireScope(OAuthScope.AK_DATA_READ);
        return Result.success(akAccountService.listBoundAccounts(UserContext.requireUid()));
    }

    /**
     * 读取目标账号或个人存档的全部已持有干员。PAT 须具备 {@code arknights-data.read} 或覆盖它的授权范围。
     *
     * <ul>
     *   <li>同时传入非空的 {@code akUid} 和 {@code source} 时，按账号列表返回的 UID 和来源查询。</li>
     *   <li>省略两个参数且 PAT 配置了 payload 时，从中读取 {@code game_uid}，去除首尾空白后必须有值。
     *       {@code source} 精确等于 {@code skland} 时将它作为森空岛游戏账号 UID，其他值或省略时作为个人存档 UID。
     *       服务按对应来源校验该条目与当前用户的绑定关系。</li>
     *   <li>省略两个参数且 PAT 未配置 payload 时，由服务选取当前用户可用的默认来源。默认来源未设置或已失效时，
     *       取最近变更的条目。没有可用来源时返回业务错误。</li>
     * </ul>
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
        UserContext.requireScope(OAuthScope.AK_DATA_READ);

        Long uid = UserContext.requireUid();
        PatPayload payload = PatContext.require().getPayload();
        OperatorListVO data;
        if (akUid != null || source != null) {
            if (!StringUtils.hasText(akUid) || !StringUtils.hasText(source)) {
                throw new BusinessException(ResultCode.PARAM_VALID_ERROR, "请同时提供非空的 akUid 和 source");
            }
            data = akAccountService.listOperators(uid, akUid, source);
        } else if (payload != null) {
            String targetAkUid = PatPayloadUtil.requireGameUid(payload);
            String payloadSource = payload.getSource();
            if (AkAccountSource.SKLAND.matches(payloadSource)) {
                data = akAccountService.listOperators(uid, targetAkUid, payloadSource);
            } else {
                data = new OperatorListVO(
                        targetAkUid, customOperatorService.listCustomOperators(uid, targetAkUid, null));
            }
        } else {
            data = akAccountService.listOperators(uid, null, null);
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, CACHE_CONTROL)
                .body(Result.success(data));
    }

    /**
     * 按来源保存干员。PAT 须具备 {@code arknights-data.write} 或覆盖它的授权范围。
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
        UserContext.requireScope(OAuthScope.AK_DATA_WRITE);
        return Result.success(akAccountService.saveOperators(UserContext.requireUid(), request));
    }
}
