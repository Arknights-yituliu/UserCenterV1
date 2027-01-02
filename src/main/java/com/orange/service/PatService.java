package com.orange.service;

import com.orange.entity.dto.pat.PatIssueByRefreshRequest;
import com.orange.entity.dto.pat.PatIssueRequest;
import com.orange.entity.vo.pat.PatIssueVO;
import com.orange.entity.vo.pat.PatVO;

import java.util.List;

/**
 * 个人访问令牌（PAT）服务
 *
 * <p>PAT 有两种使用方式，互不影响：管理面（用户自助签发 / 应用侧凭 refresh_token 签发 /
 * 列表 / 撤销）把 PAT 当作
 * 「被管理的对象」，由会话、OAuth access_token 或（仅应用侧签发）refresh_token 的持有者调用；
 * 消费面（{@code /pat/**}）把 PAT 当作请求凭证，由 {@link #resolve(String)} 解析。
 * {@code /oauth2/**} 链路始终不认 PAT。</p>
 *
 * <p>语义基线：撤销 = 删行；{@code scope} 是签发时快照、只能收敛；{@code payload} 是
 * 自定义实体 {@code PatPayload}（DB 存 JSON 文本，读取时转对象、忽略未定义字段），默认不解读，
 * 消费端用 {@code game_uid} 定位账号，终末地另用 {@code server_id} 定位服务器；
 * {@code last_used_at} 记录消费端身份验证通过时间，每枚令牌每 5 分钟最多更新一次；
 * <strong>全链路明文</strong>——不做摘要，库、Redis 预留键与列表接口都用令牌明文本身，
 * 这是明确的业务取舍，配套要求是日志/异常不落明文与存储侧最小权限。</p>
 *
 * @author UserCenter
 */
public interface PatService {

    /** 个人令牌固定使用的客户端标识（与 OAuth 个人令牌口径一致） */
    String PERSONAL_CLIENT_ID = "this_land_cloud";

    /**
     * 签发一枚 PAT
     *
     * <p>{@code name}、{@code expires_in} 必填且有效期有上限。{@code scope} 只允许
     * {@code gama-data.read}、{@code gama-data.write} 或两者组合。{@code payload} 必须指定本人的
     * 游戏档案，序列化为 JSON 文本后 ≤ 4KB。明文原样入库，后续列表接口仍可回看。</p>
     *
     * @param uid     登录用户 uid
     * @param request 签发参数
     * @return 含明文令牌的签发结果
     */
    PatIssueVO issue(Long uid, PatIssueRequest request);

    /** 在同一事务内替换本人有效 PAT，保留签发配置并重新计算原有效期。含非游戏权限时返回 90003，原令牌不变。 */
    PatIssueVO reset(Long uid, Long id);

    /**
     * 应用侧凭 OAuth refresh_token 签发一枚 PAT
     *
     * <p>与 {@link #issue} 的参数校验、明文落库、响应结构一致，差别只在认证方式与归属：
     * 凭证由请求体携带（协议级校验，不经过 access_token 拦截器），uid 与 client_id 全部取自
     * refresh_token 记录，不接受调用方指定；签发侧与应用视角列表/吊销一样要求客户端已开通
     * 直连认证能力（{@code direct_auth_enabled=1}）。</p>
     *
     * <p>直连应用作为用户侧管理入口，与 {@link #issue} 一样只允许游戏读写权限，
     * 不受 refresh_token 的 scope 限制。
     * 不消费、不轮转 refresh_token。</p>
     *
     * @param request 签发参数（含 refresh_token）
     * @return 含明文令牌的签发结果
     */
    PatIssueVO issueByRefreshToken(PatIssueByRefreshRequest request);

    /**
     * 列出当前用户的全部 PAT（含展示前缀与令牌明文）
     *
     * @param uid 用户 uid
     * @return 按签发时间倒序的令牌列表
     */
    List<PatVO> list(Long uid);

    /**
     * 按 id 撤销本人名下的一条 PAT（删除行）
     *
     * <p>幂等：id 不存在或不属于本人时视为成功，不抛异常，也不会误删他人记录。</p>
     *
     * @param uid 用户 uid
     * @param id  令牌记录主键
     */
    void revoke(Long uid, Long id);

    /** 删除档案时撤销本人所有应用中精确匹配该服角色的终末地游戏 PAT。 */
    void revokeEfProfile(Long uid, String roleId, String serverId);

    /** 解绑或删除时，仅撤销此来源下的单档案 PAT。 */
    void revokeAkProfile(Long uid, String akUid, String source);

    /**
     * 作废本人名下全部 PAT（用户自助）
     *
     * <p>用户侧直接调用，OAuth2 侧经直连应用准入校验后复用。账号侧安全事件（改密、删应用）
     * 不联动 PAT，见方案第 6 节。</p>
     *
     * @param uid 用户 uid
     */
    void revokeAllByUid(Long uid);

    /**
     * 直连应用查询当前用户的全部 PAT（跨应用）
     *
     * <p>准入：客户端必须启用、已审批且已开通直连认证能力（{@code direct_auth_enabled=1}），
     * 未开通抛 90014。仅按 {@code uid} 过滤，包含用户自助签发及其它应用签发的 PAT；
     * {@code clientId} 仅用于准入校验，不限制令牌所属应用。</p>
     *
     * @param uid      用户 uid（由 access_token 解析得出）
     * @param clientId 调用方应用 ID（由 access_token 解析得出）
     * @return 令牌列表（含明文）
     */
    List<PatVO> listByClient(Long uid, String clientId);

    /**
     * 直连应用按 id 撤销当前用户的一条 PAT（跨应用）。
     * 准入同 {@link #listByClient}；删除条件与用户侧一致，为 {@code uid + id}，幂等。
     *
     * @param uid 用户 uid（由 access_token 解析得出）
     * @param clientId 调用方应用 ID（由 access_token 解析得出）
     * @param id PAT 记录主键
     */
    void revokeByClientId(Long uid, String clientId, Long id);

    /**
     * 直连应用撤销当前用户的全部 PAT（跨应用）。准入同 {@link #listByClient}。
     *
     * @param uid 用户 uid（由 access_token 解析得出）
     * @param clientId 调用方应用 ID（由 access_token 解析得出）
     */
    void revokeAllByClient(Long uid, String clientId);

    /**
     * 直连应用按明文吊销当前用户的一条 PAT（跨应用）
     *
     * <p>按明文提交，服务端按 {@code uid + token} 精确删除，避免跨用户吊销。
     * 准入同 {@link #listByClient}；{@code clientId} 仅用于直连应用准入校验，
     * 可吊销用户自助签发及其它应用签发的 PAT。幂等，删不到也视为成功。</p>
     *
     * @param uid      用户 uid（由 access_token 解析得出）
     * @param clientId 调用方应用 ID（由 access_token 解析得出）
     * @param token    PAT 明文
     */
    void revokeByClient(Long uid, String clientId, String token);

    /**
     * 校验 PAT 明文并解析出令牌主体（仅消费端 {@code /pat/**} 使用）
     *
     * <p>接受两代令牌：带 {@code tlc_pat_} 前缀的新令牌，以及迁移进来的、不带前缀的
     * 64 位小写 hex 旧令牌。两者的区别通过 {@link PatPrincipal#isPrefixed()} 传给消费端。</p>
     *
     * <p>按令牌明文单次查库，命中且未过期才返回；格式不符、未命中、已过期一律返回
     * {@code null}，由调用方统一转成 80001，不区分具体原因、不暴露令牌状态。</p>
     *
     * <p>默认不加缓存：PAT 调用量远低于普通接口，直接读库即可；{@code tlc:pat:*} 系列键
     * 是为将来出现性能压力准备的，启用后必须同步处理撤销后的失效。</p>
     *
     * @param raw 明文令牌
     * @return 令牌主体（含 payload 解析结果）；无效或已过期时返回 null
     */
    PatPrincipal resolve(String raw);
}
