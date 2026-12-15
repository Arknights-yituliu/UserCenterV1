package com.orange.entity.dto.akoperator;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.orange.common.enums.AkAccountSource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import org.springframework.util.CollectionUtils;
import org.springframework.util.StringUtils;

import java.util.List;

/**
 * 干员数据批量保存请求参数
 *
 * <p>{@code source} 为 skland 时，上传目标由 {@code playerInfo} 指定，可携带物品、皮肤和
 * player/info 快照。其他来源按 {@code subaccountInfo} 定位已有个人存档，仅保存干员。</p>
 *
 * <p>两种来源均按干员 ID 增量保存，未提交的干员保留。</p>
 *
 * @author UserCenter
 */
public class OperatorSaveRequest {

    public static final int MAX_REQUEST_BYTES = 10 * 1024 * 1024;
    public static final int MAX_OPERATORS = 1_000;
    public static final int MAX_ITEMS = 3_000;
    public static final int MAX_SKINS = 2_000;

    /** playerData 允许的最大字符数，约 2M，足够覆盖正常账号（样例约 17 万字符） */
    public static final int PLAYER_DATA_MAX_LENGTH = 2_000_000;

    /** 本次上传的数据来源标识 */
    @NotBlank(message = "source 不能为空")
    private String source;

    /** 森空岛上传的游戏角色信息 */
    private AkPlayerInfoRequest playerInfo;

    /** 个人存档上传的目标信息 */
    private AkSubaccountInfoRequest subaccountInfo;

    /** 干员数组，空数组拒绝 */
    @NotEmpty(message = "干员数据不能为空")
    @Size(max = MAX_OPERATORS, message = "干员数量不能超过{max}条")
    @JsonDeserialize(using = AkUploadListDeserializer.class)
    @Valid
    private List<OperatorItemRequest> operators;

    /** 物品存量数组，可选；缺省或空数组表示本次不上报物品，已有物品数据保持不变 */
    @Size(max = MAX_ITEMS, message = "物品数量不能超过{max}条")
    @JsonDeserialize(using = AkUploadListDeserializer.class)
    @Valid
    private List<ItemEntryRequest> items;

    /** 已拥有皮肤数组，可选；缺省或空数组表示本次不上报皮肤，已有皮肤数据保持不变 */
    @Size(max = MAX_SKINS, message = "皮肤数量不能超过{max}条")
    @JsonDeserialize(using = AkUploadListDeserializer.class)
    @Valid
    private List<SkinEntryRequest> skins;

    /**
     * player/info 文本，可选；原样落库，服务端不解析也不要求是合法 JSON。
     * 缺省、null 或空串表示本次不上报，已有镜像保持不变
     */
    @Size(max = PLAYER_DATA_MAX_LENGTH, message = "playerData长度不能超过2000000字符")
    private String playerData;

    @JsonIgnore
    public boolean isSklandUpload() {
        return AkAccountSource.SKLAND.matches(source);
    }

    @JsonIgnore
    @AssertTrue(message = "playerInfo不能为空")
    public boolean isPlayerInfoPresent() {
        return !isSklandUpload() || playerInfo != null;
    }

    /** 仅在森空岛上传时级联校验角色信息。 */
    @JsonIgnore
    @Valid
    public AkPlayerInfoRequest getSklandPlayerInfoForValidation() {
        return isSklandUpload() ? playerInfo : null;
    }

    @JsonIgnore
    @AssertTrue(message = "subaccountInfo.subaccountUid 不能为空")
    public boolean isSubaccountUidPresent() {
        return !isCustomUpload()
                || (subaccountInfo != null && StringUtils.hasText(subaccountInfo.getSubaccountUid()));
    }

    @JsonIgnore
    @AssertTrue(message = "个人存档上传仅支持干员数据，不能携带非空 items、skins 或 playerData")
    public boolean isExtraDataSupported() {
        return !isCustomUpload()
                || (CollectionUtils.isEmpty(items) && CollectionUtils.isEmpty(skins)
                    && !StringUtils.hasLength(playerData));
    }

    private boolean isCustomUpload() {
        return StringUtils.hasText(source) && !isSklandUpload();
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public AkPlayerInfoRequest getPlayerInfo() {
        return playerInfo;
    }

    public void setPlayerInfo(AkPlayerInfoRequest playerInfo) {
        this.playerInfo = playerInfo;
    }

    public AkSubaccountInfoRequest getSubaccountInfo() {
        return subaccountInfo;
    }

    public void setSubaccountInfo(AkSubaccountInfoRequest subaccountInfo) {
        this.subaccountInfo = subaccountInfo;
    }

    public List<OperatorItemRequest> getOperators() {
        return operators;
    }

    public void setOperators(List<OperatorItemRequest> operators) {
        this.operators = operators;
    }

    public List<ItemEntryRequest> getItems() {
        return items;
    }

    public void setItems(List<ItemEntryRequest> items) {
        this.items = items;
    }

    public List<SkinEntryRequest> getSkins() {
        return skins;
    }

    public void setSkins(List<SkinEntryRequest> skins) {
        this.skins = skins;
    }

    public String getPlayerData() {
        return playerData;
    }

    public void setPlayerData(String playerData) {
        this.playerData = playerData;
    }
}
