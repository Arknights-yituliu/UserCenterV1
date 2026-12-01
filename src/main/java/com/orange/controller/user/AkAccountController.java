package com.orange.controller.user;

import com.orange.common.context.UserContext;
import com.orange.common.util.Result;
import com.orange.entity.dto.akoperator.AkAccountNoteUpdateRequest;
import com.orange.entity.dto.akoperator.AkDefaultSourceRequest;
import com.orange.entity.dto.akoperator.AkProfileCreateRequest;
import com.orange.entity.dto.akoperator.OperatorSaveRequest;
import com.orange.entity.vo.akoperator.AkAccountNoteVO;
import com.orange.entity.vo.akoperator.AkAccountVO;
import com.orange.entity.vo.akoperator.AkProfileCreateResultVO;
import com.orange.entity.vo.akoperator.ItemListVO;
import com.orange.entity.vo.akoperator.OperatorListVO;
import com.orange.entity.vo.akoperator.OperatorSaveResultVO;
import com.orange.entity.vo.akoperator.SkinListVO;
import com.orange.service.AkAccountService;
import com.orange.service.AkOperatorStateCustomService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 游戏账号与干员数据接口（需登录态，路径由 /user/** 会话拦截器保护）
 *
 * <p>本接口由应用处理的成功与失败统一返回 HTTP 200，客户端只看 JSON 的 code 字段；
 * 参数校验与登录鉴权失败的转换由
 * {@link com.orange.common.exception.AkAccountExceptionHandler} 限定在本控制器内完成。</p>
 *
 * @author UserCenter
 */
@Tag(name = "游戏账号与干员数据接口")
@RestController
@RequestMapping("/user/ak-accounts")
public class AkAccountController {

    /** 干员全量读取响应的缓存策略：仅允许私人缓存且每次都要回源校验，不得被公共缓存共享 */
    private static final String OPERATOR_CACHE_CONTROL = "private, no-cache";

    private final AkAccountService akAccountService;

    private final AkOperatorStateCustomService akOperatorStateCustomService;

    /**
     * 构造器注入服务
     *
     * @param akAccountService        游戏账号与干员数据服务
     * @param akOperatorStateCustomService 个人存档干员数据服务
     */
    public AkAccountController(AkAccountService akAccountService,
                               AkOperatorStateCustomService akOperatorStateCustomService) {
        this.akAccountService = akAccountService;
        this.akOperatorStateCustomService = akOperatorStateCustomService;
    }

    /**
     * 查询当前用户已绑定的游戏账号列表（不含干员正文）
     *
     * @return 已绑定游戏账号列表
     */
    @Operation(summary = "查询已绑定的游戏账号列表")
    @GetMapping
    public Result<List<AkAccountVO>> listAccounts() {
        return Result.success(akAccountService.listBoundAccounts(UserContext.requireUid()));
    }

    @Operation(summary = "更新当前用户的游戏档案备注")
    @PostMapping("/note/update")
    public Result<AkAccountNoteVO> updateAccountNote(@Valid @RequestBody AkAccountNoteUpdateRequest request) {
        return Result.success(akAccountService.updateAccountNote(
                UserContext.requireUid(), request.akUid(), request.source(), request.note()));
    }

    /**
     * 全量读取干员数据：始终返回该条目全部干员，星级筛选由调用方完成
     *
     * <p>数据来源可由 {@code source} 显式指定；不传 {@code akUid} 时按用户设置的默认来源读取，
     * 未设置默认来源时回退到最近变更的条目。</p>
     *
     * @param akUid  数据条目 UID：森空岛条目传游戏账号 UID，个人存档传完整存档 UID，不传则取默认来源
     * @param source 账号列表返回的来源，指定 akUid 时省略来源会读取森空岛
     * @return 干员全量数据，响应仅允许私人缓存
     */
    @Operation(summary = "全量读取干员数据")
    @GetMapping("/operators")
    public ResponseEntity<Result<OperatorListVO>> listOperators(
            @RequestParam(value = "akUid", required = false) String akUid,
            @RequestParam(value = "source", required = false) String source) {
        OperatorListVO data = akAccountService.listOperators(UserContext.requireUid(), akUid, source);
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, OPERATOR_CACHE_CONTROL)
                .body(Result.success(data));
    }

    /**
     * 设置当前用户的默认数据来源：读取干员数据不传 akUid 时返回该条目
     *
     * @param request 设置参数（source + 对应来源的 akUid）
     * @return 操作结果
     */
    @Operation(summary = "设置默认展示的数据来源")
    @PostMapping("/default/update")
    public Result<Void> setDefaultSource(@Valid @RequestBody AkDefaultSourceRequest request) {
        akAccountService.setDefaultSource(UserContext.requireUid(), request.getAkUid(), request.getSource());
        return Result.success();
    }

    /**
     * 解除当前用户与森空岛游戏账号的绑定
     *
     * <p>只解除绑定关系并清除指向该账号的默认偏好；角色信息、干员数据与物品存量按
     * ak_uid 共享，不随解绑删除，其他绑定用户与后续重新导入不受影响。</p>
     *
     * @param akUid 游戏账号 UID，必须是当前用户已绑定的账号
     * @return 操作结果
     */
    @Operation(summary = "解除游戏账号绑定")
    @DeleteMapping
    public Result<Void> unbindAccount(@RequestParam("akUid") String akUid) {
        akAccountService.unbindAccount(UserContext.requireUid(), akUid);
        return Result.success();
    }

    /**
     * 全量读取游戏账号物品存量：返回该账号最近一次上报的完整物品快照
     *
     * @param akUid 游戏账号 UID，必须是当前用户已绑定的账号
     * @return 物品全量数据与最近上传时间，响应仅允许私人缓存
     */
    @Operation(summary = "全量读取物品存量")
    @GetMapping("/items")
    public ResponseEntity<Result<ItemListVO>> listItems(@RequestParam("akUid") String akUid) {
        ItemListVO data = akAccountService.listItems(UserContext.requireUid(), akUid);
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, OPERATOR_CACHE_CONTROL)
                .body(Result.success(data));
    }

    /**
     * 全量读取游戏账号已拥有皮肤：返回该账号当前完整的皮肤集合
     *
     * <p>只返回皮肤编码与获得时间，名称、画师、系列与立绘由调用方关联游戏静态数据补全。</p>
     *
     * @param akUid 游戏账号 UID，必须是当前用户已绑定的账号
     * @return 皮肤全量数据与最近变更时间，响应仅允许私人缓存
     */
    @Operation(summary = "全量读取已拥有皮肤")
    @GetMapping("/skins")
    public ResponseEntity<Result<SkinListVO>> listSkins(@RequestParam("akUid") String akUid) {
        SkinListVO data = akAccountService.listSkins(UserContext.requireUid(), akUid);
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, OPERATOR_CACHE_CONTROL)
                .body(Result.success(data));
    }

    /**
     * 按来源保存森空岛账号或个人存档中的干员数据
     *
     * @param request 保存参数，森空岛使用 playerInfo.akUid，个人存档使用 subaccountInfo.subaccountUid
     * @return 新增/更新/未变更条数统计
     */
    @Operation(summary = "按来源保存干员数据")
    @PostMapping("/operators/save")
    public Result<OperatorSaveResultVO> saveOperators(@Valid @RequestBody OperatorSaveRequest request) {
        return Result.success(akAccountService.saveOperators(UserContext.requireUid(), request));
    }

    @Operation(summary = "创建或获取个人存档")
    @PostMapping("/profiles")
    public Result<AkProfileCreateResultVO> createProfile(@Valid @RequestBody AkProfileCreateRequest request) {
        return Result.success(akOperatorStateCustomService.createProfile(
                UserContext.requireUid(), request.subaccountUid(), request.source(), request.note()));
    }

    @Operation(summary = "删除个人存档或解除森空岛账号绑定")
    @DeleteMapping("/profiles")
    public Result<Void> deleteProfile(@RequestParam(value = "akUid", required = false) String akUid,
                                      @RequestParam(value = "source", required = false) String source,
                                      @RequestParam(value = "subaccountUid", required = false) String subaccountUid) {
        akAccountService.deleteProfile(UserContext.requireUid(), akUid, source, subaccountUid);
        return Result.success();
    }
}
