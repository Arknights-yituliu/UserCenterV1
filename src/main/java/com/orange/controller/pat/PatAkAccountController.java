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
 * 使用个人访问令牌（PAT）读取和上传明日方舟干员数据，接口前缀为 {@code /pat/ak-accounts}。
 *
 * <p>{@link com.orange.interceptor.PatAuthInterceptor} 验证令牌后，将用户中心 UID 和授权范围写入
 * {@link UserContext}，并将包含令牌前缀标记和 payload 的主体写入 {@link PatContext}。
 * 控制器从这些上下文获取身份与授权信息，再根据接口用途确定目标数据。</p>
 *
 * <p>读取和上传分别复用 OAuth 对应接口的数据结构和 {@link AkAccountService} 的业务逻辑。</p>
 *
 * @author UserCenter
 */
@Tag(name = "PAT 干员数据接口")
@RestController
@RequestMapping("/pat/ak-accounts")
public class PatAkAccountController {

    /** {@code private} 仅允许私人缓存，{@code no-cache} 要求复用缓存前向服务端重新验证。 */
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
     * 读取目标账号或个人存档的全部已持有干员。PAT 须具备 {@code arknights-data.read} 或覆盖它的授权范围。
     *
     * <ul>
     *   <li>带 {@code tlc_pat_} 前缀的 PAT 从 payload 读取 {@code game_uid}，去除首尾空白后必须有值。
     *       {@code source} 精确等于 {@code custom} 时将它作为个人存档 UID，否则将它作为森空岛游戏账号 UID。
     *       服务按对应来源校验该条目与当前用户的绑定关系。</li>
     *   <li>无前缀的旧 PAT 由服务选取当前用户可用的默认来源。默认来源未设置或已失效时，
     *       取最近变更的条目。没有可用来源时返回业务错误。</li>
     * </ul>
     *
     * <p>接口忽略额外的查询参数，目标由 PAT 的配置或当前用户的默认来源规则确定。</p>
     *
     * @return 与 OAuth 读取接口结构相同的结果，包含目标条目 UID 和已持有干员列表。
     *         条目存在但没有已持有干员时，列表为空
     */
    @Operation(summary = "读取 PAT 对应用户的游戏账号干员数据（PAT）")
    @GetMapping("/operators")
    public ResponseEntity<Result<OperatorListVO>> listOperators() {
        // PAT 拦截器已验证令牌并写入 scope。这里检查该令牌是否获准读取明日方舟数据。
        UserContext.requireScope(OAuthScope.AK_DATA_READ);

        // 旧 PAT 保留两个 null。服务层用这两个空值进入默认来源分支。
        String targetAkUid = null;
        String source = null;
        PatPrincipal principal = PatContext.require();
        if (principal.isPrefixed()) {
            // game_uid 缺失或为空白时直接报错，防止服务层把空 UID 当作读取默认来源的请求。
            PatPayload payload = principal.getPayload();
            targetAkUid = PatPayloadUtil.requireGameUid(payload);
            source = (AkAccountSource.CUSTOM.matches(payload.getSource())
                    ? AkAccountSource.CUSTOM : AkAccountSource.SKLAND).getValue();
        }

        // 服务以 PAT 认证得到的用户中心 UID 校验目标账号或个人存档的绑定关系。
        OperatorListVO data = akAccountService.listOperators(
                UserContext.requireUid(), targetAkUid, source);
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, OPERATOR_CACHE_CONTROL)
                .body(Result.success(data));
    }

    /**
     * 批量保存游戏角色信息和干员数据。PAT 须具备 {@code arknights-data.write} 或覆盖它的授权范围。
     *
     * <p>Spring 在调用方法前校验请求体，要求包含 {@code playerInfo} 和非空的 {@code operators}。
     * {@code playerInfo.akUid} 指定目标游戏账号，用户中心 UID 来自已认证的 PAT。
     * 保存服务按游戏账号限流，并在写入事务中为当前用户建立首次上传的绑定。</p>
     *
     * <p>干员按本次提交的 ID 新增或更新，未提交的干员记录予以保留。可选的 {@code items} 和
     * {@code skins} 收到非空数组时分别覆盖物品快照和全量对齐皮肤集合，非空 {@code playerData}
     * 则原样覆盖角色数据镜像。</p>
     *
     * @param request 与 OAuth 上传接口共用的保存请求，包含角色信息、干员列表及可选的物品、皮肤和角色数据镜像
     * @return 干员记录的新增、更新与未变更数量，三项之和等于本次提交的干员记录数
     */
    @Operation(summary = "批量保存角色信息与干员数据（PAT）")
    @PostMapping("/operators/save")
    public Result<OperatorSaveResultVO> saveOperators(@Valid @RequestBody OperatorSaveRequest request) {
        UserContext.requireScope(OAuthScope.AK_DATA_WRITE);
        // 写入只从 PAT 取用户身份，目标游戏账号由保存服务从 playerInfo.akUid 读取。
        return Result.success(akAccountService.saveOperators(UserContext.requireUid(), request));
    }
}
