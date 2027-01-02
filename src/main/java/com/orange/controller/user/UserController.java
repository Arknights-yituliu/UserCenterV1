package com.orange.controller.user;

import com.orange.common.context.UserContext;
import com.orange.common.util.RequestUtil;
import com.orange.common.util.Result;
import com.orange.entity.dto.user.BindEmailRequest;
import com.orange.entity.dto.user.ChangeEmailRequest;
import com.orange.entity.dto.user.ClientAuthorizationRevokeRequest;
import com.orange.entity.dto.user.DeleteAccountRequest;
import com.orange.entity.dto.user.SendNewEmailCodeRequest;
import com.orange.entity.dto.user.UpdatePasswordRequest;
import com.orange.entity.dto.user.UpdateProfileRequest;
import com.orange.entity.dto.user.UserScopeRequest;
import com.orange.entity.vo.SessionVO;
import com.orange.entity.vo.UserInfoVO;
import com.orange.entity.vo.oauth.OAuthClientGrantGroupVO;
import com.orange.entity.vo.oauth.OAuthUserScopeVO;
import com.orange.service.AccountDeletionService;
import com.orange.service.OAuthTokenService;
import com.orange.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 用户自助接口（需登录态）
 *
 * @author UserCenter
 */
@Tag(name = "用户自助接口")
@RestController
@RequestMapping("/user")
public class UserController {

    private final UserService userService;

    private final OAuthTokenService oauthTokenService;

    private final AccountDeletionService accountDeletionService;

    /**
     * 构造器注入服务
     *
     * @param userService       用户服务
     * @param oauthTokenService OAuth 令牌服务（查询我的第三方应用授权）
     * @param accountDeletionService 账户注销服务
     */
    public UserController(UserService userService, OAuthTokenService oauthTokenService,
                          AccountDeletionService accountDeletionService) {
        this.userService = userService;
        this.oauthTokenService = oauthTokenService;
        this.accountDeletionService = accountDeletionService;
    }

    @Operation(summary = "发送账户注销验证码（发往当前绑定邮箱）")
    @PostMapping("/account/send-delete-code")
    public Result<Void> sendAccountDeletionCode(HttpServletRequest httpRequest) {
        accountDeletionService.sendDeletionCode(UserContext.requireUid(), RequestUtil.getIp(httpRequest));
        return Result.success();
    }

    /** 注销当前会话所属账户，先校验绑定邮箱验证码，保存审计并保留游戏数据。 */
    @Operation(summary = "永久注销当前账户（会话及邮箱验证码认证，保留游戏数据）")
    @PostMapping("/account/delete")
    public Result<Void> deleteAccount(@Valid @RequestBody DeleteAccountRequest request) {
        accountDeletionService.deleteAccount(UserContext.requireUid(), request.getCode());
        return Result.success();
    }

    /**
     * 获取当前用户资料
     *
     * @return 用户信息
     */
    @Operation(summary = "获取当前用户资料")
    @GetMapping("/profile")
    public Result<UserInfoVO> getProfile() {
        return Result.success(userService.getProfile(UserContext.requireUid()));
    }

    @Operation(summary = "校验当前登录用户是否为平台管理员")
    @GetMapping("/admin/check")
    public ResponseEntity<Result<Boolean>> checkAdmin() {
        boolean admin = userService.isAdmin(UserContext.requireUid());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(Result.success(admin));
    }

    /**
     * 修改个人资料（昵称/头像）
     *
     * @param request 修改参数
     * @return 统一返回结果
     */
    @Operation(summary = "修改个人资料")
    @PostMapping("/profile/update")
    public Result<Void> updateProfile(@Valid @RequestBody UpdateProfileRequest request) {
        userService.updateProfile(UserContext.requireUid(), request);
        return Result.success();
    }

    /**
     * 修改密码（需旧密码）
     *
     * @param request 修改参数
     * @return 统一返回结果
     */
    @Operation(summary = "修改密码")
    @PostMapping("/password")
    public Result<Void> updatePassword(@Valid @RequestBody UpdatePasswordRequest request) {
        userService.updatePassword(UserContext.requireUid(), request);
        return Result.success();
    }

    /**
     * 绑定邮箱（面向无邮箱用户，验证新邮箱所有权）
     *
     * @param request 绑定参数
     * @return 统一返回结果
     */
    @Operation(summary = "绑定邮箱")
    @PostMapping("/email/bind")
    public Result<Void> bindEmail(@Valid @RequestBody BindEmailRequest request) {
        userService.bindEmail(UserContext.requireUid(), request);
        return Result.success();
    }

    /**
     * 发送换绑邮箱验证码（登录态，发到当前绑定邮箱，前端无需传邮箱）
     *
     * @param httpRequest HTTP 请求（取 IP 限流）
     * @return 统一返回结果
     */
    @Operation(summary = "发送换绑邮箱验证码")
    @PostMapping("/email/send-change-code")
    public Result<Void> sendChangeEmailCode(HttpServletRequest httpRequest) {
        userService.sendChangeEmailCode(UserContext.requireUid(), RequestUtil.getIp(httpRequest));
        return Result.success();
    }

    @Operation(summary = "换绑时向新邮箱发送验证码")
    @PostMapping("/email/send-new-code")
    public Result<Void> sendNewEmailCode(@Valid @RequestBody SendNewEmailCodeRequest request,
                                         HttpServletRequest httpRequest) {
        userService.sendNewEmailCode(UserContext.requireUid(), request.email(), RequestUtil.getIp(httpRequest));
        return Result.success();
    }

    /**
     * 换绑邮箱（需同时验证旧邮箱与新邮箱）
     *
     * @param request 换绑参数
     * @return 统一返回结果
     */
    @Operation(summary = "换绑邮箱")
    @PostMapping("/email/change")
    public Result<Void> changeEmail(@Valid @RequestBody ChangeEmailRequest request) {
        userService.changeEmail(UserContext.requireUid(), request);
        return Result.success();
    }

    /**
     * 查看当前用户的登录设备列表
     *
     * @return 会话列表
     */
    @Operation(summary = "查看登录设备列表")
    @GetMapping("/sessions")
    public ResponseEntity<Result<List<SessionVO>>> listSessions(HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(
                Result.success(userService.listSessions(UserContext.requireUid(), RequestUtil.resolveToken(request))));
    }

    /**
     * 查看我授权过的第三方应用列表（按应用分组：一组一条应用，组内为逐次授权）
     *
     * @return 按应用分组的授权列表
     */
    @Operation(summary = "查看我的第三方应用授权列表")
    @GetMapping("/oauth/grants")
    public Result<List<OAuthClientGrantGroupVO>> listRefreshTokens() {
        return Result.success(oauthTokenService.listUserRefreshTokens(UserContext.requireUid()));
    }

    /**
     * 撤销我对某第三方应用的授权（删除该应用下的全部令牌并按应用置台账为已吊销）
     *
     * @param request 撤销请求（应用客户端 ID）
     * @return 空结果
     */
    @Operation(summary = "撤销我对某第三方应用的授权")
    @PostMapping("/oauth/grants/revoke")
    public Result<Void> revokeClientAuthorization(
            @Valid @RequestBody ClientAuthorizationRevokeRequest request) {
        oauthTokenService.revokeClientAuthorization(
                UserContext.requireUid(), request.getClientId());
        return Result.success(null);
    }

    /**
     * 查看我对某第三方应用的授权范围（当前已授予权限 + 该应用可选权限）
     *
     * @param clientId 应用客户端 ID
     * @return 已授予权限与可选权限，供前端渲染勾选状态
     */
    @Operation(summary = "查看我对某第三方应用的授权范围")
    @GetMapping("/oauth/grants/scopes")
    public Result<OAuthUserScopeVO> listGrantScopes(@RequestParam("client_id") String clientId) {
        return Result.success(oauthTokenService.getUserScopeInfo(UserContext.requireUid(), clientId));
    }

    /**
     * 为我授权的第三方应用追加权限（只增不减）
     *
     * <p>追加的权限必须是系统可授予的权限（不受该应用登记范围限制）；结果会写入用户自定义
     * 授权范围表，并同步到已签发令牌，因此立即生效且下次授权自动延续。</p>
     *
     * @param request 追加请求（应用客户端 ID + 权限标识列表）
     * @return 空结果
     */
    @Operation(summary = "追加第三方应用授权权限")
    @PostMapping("/oauth/grants/scopes/grant")
    public Result<Void> grantScopes(@Valid @RequestBody UserScopeRequest request) {
        oauthTokenService.grantUserScopes(
                UserContext.requireUid(), request.getClientId(), request.getScopes());
        return Result.success(null);
    }

    /**
     * 取消我对某第三方应用的已授权权限（只减不增）
     *
     * <p>取消后剩余权限不可为空；若要彻底收回该应用，请改用整体撤销授权。</p>
     *
     * @param request 取消请求（应用客户端 ID + 权限标识列表）
     * @return 空结果
     */
    @Operation(summary = "取消第三方应用授权权限")
    @PostMapping("/oauth/grants/scopes/revoke")
    public Result<Void> revokeScopes(@Valid @RequestBody UserScopeRequest request) {
        oauthTokenService.revokeUserScopes(
                UserContext.requireUid(), request.getClientId(), request.getScopes());
        return Result.success(null);
    }

    /**
     * 踢指定设备下线
     *
     * @param sessionId 目标会话标识
     * @return 统一返回结果
     */
    @Operation(summary = "踢指定设备下线")
    @PostMapping("/sessions/{sessionId}/kick")
    public Result<Void> kickSession(@PathVariable("sessionId") String sessionId, HttpServletRequest request) {
        userService.kickSession(UserContext.requireUid(), sessionId, RequestUtil.resolveToken(request));
        return Result.success();
    }
}
