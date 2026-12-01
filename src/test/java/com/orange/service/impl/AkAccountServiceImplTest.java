package com.orange.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.orange.common.exception.BusinessException;
import com.orange.entity.dto.akoperator.AkPlayerInfoRequest;
import com.orange.entity.dto.akoperator.OperatorItemRequest;
import com.orange.entity.dto.akoperator.OperatorSaveRequest;
import com.orange.entity.dto.akoperator.AkSubaccountInfoRequest;
import com.orange.entity.po.AkAccountBinding;
import com.orange.entity.po.AkDefaultSource;
import com.orange.entity.po.AkOperatorState;
import com.orange.entity.po.AkAccountBindingCustom;
import com.orange.entity.vo.akoperator.AkAccountVO;
import com.orange.entity.vo.akoperator.OperatorListVO;
import com.orange.entity.vo.akoperator.OperatorSaveResultVO;
import com.orange.entity.vo.akoperator.OperatorVO;
import com.orange.mapper.ak.AkAccountBindingMapper;
import com.orange.mapper.ak.AkDefaultSourceMapper;
import com.orange.mapper.ak.AkAccountBindingCustomMapper;
import com.orange.mapper.ak.AkOperatorStateMapper;
import com.orange.service.AkOperatorStateCustomService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AkAccountServiceImplTest {

    private static final long UID = 1001L;

    private static final String PROFILE = "1001_1";

    @Mock
    private AkAccountBindingMapper bindingMapper;

    @Mock
    private AkDefaultSourceMapper defaultSourceMapper;


    @Mock
    private AkOperatorStateMapper operatorMapper;

    @Mock
    private com.orange.mapper.ak.AkItemDataMapper itemDataMapper;

    @Mock
    private AkAccountBindingCustomMapper customBindingMapper;

    @Mock
    private com.orange.mapper.ak.AkSkinStateMapper skinMapper;

    @Mock
    private AkOperatorStateCustomService customOperatorService;

    @Mock
    private AkOperatorSaveExecutor saveExecutor;

    @Mock
    private AkAccountUnbindExecutor unbindExecutor;

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Test
    void listsBindingsByOwnerWithoutClientScope() {
        when(bindingMapper.selectByOwnerOrderByUpdateTime(UID)).thenReturn(Collections.emptyList());

        assertThat(service().listBoundAccounts(UID)).isEmpty();

        verify(bindingMapper).selectByOwnerOrderByUpdateTime(UID);
    }

    @ParameterizedTest
    @CsvSource({"import,import", "skland,custom"})
    void appendsCustomAccountWithSourceAndNote(String storedSource, String listedSource) {
        when(bindingMapper.selectByOwnerOrderByUpdateTime(UID)).thenReturn(Collections.emptyList());
        LocalDateTime time = LocalDateTime.of(2026, 1, 2, 0, 0);
        AkAccountBindingCustom profile = customProfile(time);
        profile.setSource(storedSource);
        profile.setNote("主号备注");
        when(customBindingMapper.listByOwner(UID)).thenReturn(List.of(profile));

        List<AkAccountVO> accounts = service().listBoundAccounts(UID);

        assertThat(accounts).hasSize(1);
        assertThat(accounts.get(0).getAkUid()).isEqualTo(PROFILE);
        assertThat(accounts.get(0).getSource()).isEqualTo(listedSource);
        assertThat(accounts.get(0).getCreateTime()).isEqualTo(time);
        assertThat(accounts.get(0).getNote()).isEqualTo("主号备注");
        assertThat(accounts.get(0).getUpdateTime()).isEqualTo(time);
        assertThat(accounts.get(0).getChannelName()).isEmpty();
        assertThat(accounts.get(0).getChannelMasterId()).isEmpty();
        assertThat(accounts.get(0).getNickName()).isEmpty();
    }

    @Test
    void readsOperatorsUsingOwnerBindingWithoutClientScope() {
        when(bindingMapper.countBinding("ak-1", UID)).thenReturn(1);
        when(operatorMapper.selectByAkUid("ak-1")).thenReturn(Collections.emptyList());

        OperatorListVO result = service().listOperators(UID, "ak-1", null);

        assertThat(result.getAkUid()).isEqualTo("ak-1");
        assertThat(result.getItems()).isEmpty();
        verify(bindingMapper).countBinding("ak-1", UID);
    }

    @Test
    void rejectsItemsWhenAkUidIsNotBound() {
        when(bindingMapper.countBinding("ak-1", UID)).thenReturn(0);

        assertThatThrownBy(() -> service().listItems(UID, "ak-1"))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 80008);
        verify(itemDataMapper, never()).selectByAkUid(anyString());
    }

    @Test
    void returnsEmptyItemsWhenAccountNeverUploadedItems() {
        when(bindingMapper.countBinding("ak-1", UID)).thenReturn(1);
        when(itemDataMapper.selectByAkUid("ak-1")).thenReturn(null);

        com.orange.entity.vo.akoperator.ItemListVO result = service().listItems(UID, "ak-1");

        assertThat(result.getAkUid()).isEqualTo("ak-1");
        assertThat(result.getItems()).isEmpty();
        assertThat(result.getUpdateTime()).isNull();
    }

    @Test
    void parsesItemsFromStoredJsonSnapshot() {
        when(bindingMapper.countBinding("ak-1", UID)).thenReturn(1);
        com.orange.entity.po.AkItemData data = new com.orange.entity.po.AkItemData();
        data.setAkUid("ak-1");
        data.setItemData("[{\"itemId\":\"3001\",\"count\":111},{\"itemId\":\"3003\",\"count\":5}]");
        data.setUpdateTime(LocalDateTime.of(2026, 11, 2, 12, 0));
        when(itemDataMapper.selectByAkUid("ak-1")).thenReturn(data);

        com.orange.entity.vo.akoperator.ItemListVO result = service().listItems(UID, "ak-1");

        assertThat(result.getItems()).hasSize(2);
        assertThat(result.getItems().get(0).getItemId()).isEqualTo("3001");
        assertThat(result.getItems().get(0).getCount()).isEqualTo(111L);
        assertThat(result.getItems().get(1).getItemId()).isEqualTo("3003");
        assertThat(result.getItems().get(1).getCount()).isEqualTo(5L);
        assertThat(result.getUpdateTime()).isEqualTo(data.getUpdateTime());
    }

    @Test
    void readsSelectedCustomAccountBinding() {
        OperatorVO item = new OperatorVO();
        item.setId("char-1");
        when(customOperatorService.listCustomOperators(UID, PROFILE, "import")).thenReturn(List.of(item));

        OperatorListVO result = service().listOperators(UID, PROFILE, "import");

        assertThat(result.getAkUid()).isEqualTo(PROFILE);
        assertThat(result.getItems()).containsExactly(item);
        verify(bindingMapper, never()).countBinding(anyString(), eq(UID));
    }

    @Test
    void explicitSklandAndOmittedSourceUseGameBindingEvenForProfileShapedId() {
        String game = "1001_main";
        when(bindingMapper.countBinding(game, UID)).thenReturn(1);
        assertThat(service().listOperators(UID, game, null).getItems()).isEmpty();
        assertThat(service().listOperators(UID, game, "skland").getItems()).isEmpty();
        verifyNoInteractions(customOperatorService);
    }

    @Test
    void filtersOutUnownedOperatorsFromAutomaticData() {
        when(bindingMapper.countBinding("ak-1", UID)).thenReturn(1);
        AkOperatorState owned = new AkOperatorState();
        owned.setId(1L);
        owned.setAkUid("ak-1");
        owned.setOperatorId("char-1");
        owned.setOwned(1);
        AkOperatorState unowned = new AkOperatorState();
        unowned.setId(2L);
        unowned.setAkUid("ak-1");
        unowned.setOperatorId("char-2");
        unowned.setOwned(0);
        when(operatorMapper.selectByAkUid("ak-1")).thenReturn(List.of(owned, unowned));

        OperatorListVO result = service().listOperators(UID, "ak-1", null);

        assertThat(result.getItems()).hasSize(1);
        assertThat(result.getItems().get(0).getId()).isEqualTo("char-1");
    }

    @Test
    void putsDefaultSourceFirstEvenWhenAnotherEntryChangedLater() {
        AkAccountBinding binding = new AkAccountBinding();
        binding.setAkUid("ak-1");
        binding.setOwnerUid(UID);
        binding.setCreateTime(LocalDateTime.of(2026, 1, 1, 0, 0));
        binding.setUpdateTime(LocalDateTime.of(2026, 1, 2, 0, 0));
        when(bindingMapper.selectByOwnerOrderByUpdateTime(UID)).thenReturn(List.of(binding));

        LocalDateTime time = LocalDateTime.of(2026, 1, 3, 0, 0);
        AkAccountBindingCustom profile = customProfile(time);
        when(customBindingMapper.listByOwner(UID)).thenReturn(List.of(profile));

        AkDefaultSource preference = new AkDefaultSource();
        preference.setUid(UID);
        preference.setSource("skland");
        preference.setAkUid("ak-1");
        when(defaultSourceMapper.selectByUid(UID)).thenReturn(preference);

        List<AkAccountVO> accounts = service().listBoundAccounts(UID);

        assertThat(accounts).hasSize(2);
        assertThat(accounts.get(0).getAkUid()).isEqualTo("ak-1");
        assertThat(accounts.get(0).isDefaultFlag()).isTrue();
        assertThat(accounts.get(1).getAkUid()).isEqualTo(PROFILE);
        assertThat(accounts.get(1).isDefaultFlag()).isFalse();
    }

    @Test
    void leavesNoDefaultFlagWhenPreferenceTargetIsMissing() {
        LocalDateTime time = LocalDateTime.of(2026, 1, 3, 0, 0);
        AkAccountBindingCustom profile = customProfile(time);
        when(customBindingMapper.listByOwner(UID)).thenReturn(List.of(profile));

        AkDefaultSource preference = new AkDefaultSource();
        preference.setUid(UID);
        preference.setSource("skland");
        preference.setAkUid("ak-missing");
        when(defaultSourceMapper.selectByUid(UID)).thenReturn(preference);

        List<AkAccountVO> accounts = service().listBoundAccounts(UID);

        assertThat(accounts).hasSize(1);
        assertThat(accounts.get(0).isDefaultFlag()).isFalse();
    }

    @Test
    void readsDefaultSourceWhenAkUidIsAbsent() {
        AkDefaultSource preference = new AkDefaultSource();
        preference.setUid(UID);
        preference.setSource("custom");
        preference.setAkUid(PROFILE);
        when(defaultSourceMapper.selectByUid(UID)).thenReturn(preference);
        when(bindingMapper.selectByOwnerOrderByUpdateTime(UID)).thenReturn(Collections.emptyList());

        LocalDateTime time = LocalDateTime.of(2026, 1, 2, 0, 0);
        AkAccountBindingCustom profile = customProfile(time);
        when(customBindingMapper.listByOwner(UID)).thenReturn(List.of(profile));

        OperatorVO item = new OperatorVO();
        item.setId("char-1");
        when(customOperatorService.listCustomOperators(UID, PROFILE, "import")).thenReturn(List.of(item));

        OperatorListVO result = service().listOperators(UID, null, null);

        assertThat(result.getAkUid()).isEqualTo(PROFILE);
        assertThat(result.getItems()).containsExactly(item);
    }

    @Test
    void rejectsSourceWhenAkUidIsAbsent() {
        assertThatThrownBy(() -> service().listOperators(UID, null, "custom"))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 10002);
        verify(bindingMapper, never()).selectByOwnerOrderByUpdateTime(UID);
    }

    @Test
    void requiresMatchingProfileSourceWhenSettingDefault() {
        when(customBindingMapper.lockSource(UID, PROFILE)).thenReturn("import");
        for (String source : List.of("custom", "IMPORT", " import ")) {
            assertThatThrownBy(() -> service().setDefaultSource(UID, PROFILE, source))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("code", 10002);
        }
        verifyNoInteractions(defaultSourceMapper);
    }

    @Test
    void rejectsDefaultReadWhenUserHasNoSource() {
        when(bindingMapper.selectByOwnerOrderByUpdateTime(UID)).thenReturn(Collections.emptyList());

        assertThatThrownBy(() -> service().listOperators(UID, null, null))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 10002);
    }

    @Test
    void setsSklandDefaultAfterOwnershipCheck() {
        when(bindingMapper.countBinding("ak-1", UID)).thenReturn(1);

        service().setDefaultSource(UID, "ak-1", "skland");

        verify(defaultSourceMapper).upsert(UID, "skland", "ak-1");
    }

    @Test
    void rejectsSklandDefaultWhenAccountNotBound() {
        when(bindingMapper.countBinding("ak-1", UID)).thenReturn(0);

        assertThatThrownBy(() -> service().setDefaultSource(UID, "ak-1", "skland"))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 80008);
        verify(defaultSourceMapper, never()).upsert(eq(UID), anyString(), anyString());
    }

    @Test
    void setsDefaultStorageTypeWhenPlatformSourceMatches() {
        when(customBindingMapper.lockSource(UID, PROFILE)).thenReturn("import");

        service().setDefaultSource(UID, PROFILE, "import");

        verify(defaultSourceMapper).upsert(UID, "custom", PROFILE);
    }

    @Test
    void rejectsDefaultWhenCustomProfileIsMissing() {
        when(customBindingMapper.lockSource(UID, PROFILE)).thenReturn(null);

        assertThatThrownBy(() -> service().setDefaultSource(UID, PROFILE, "custom"))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 10002);
        verify(defaultSourceMapper, never()).upsert(eq(UID), anyString(), anyString());
    }

    @Test
    void rejectsUnbindWhenAccountNotBound() {
        when(bindingMapper.countBinding("ak-1", UID)).thenReturn(0);

        assertThatThrownBy(() -> service().unbindAccount(UID, "ak-1"))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 80008);
        verify(unbindExecutor, never()).unbind(UID, "ak-1");
    }

    @Test
    void unbindsAccountWhenBound() {
        when(bindingMapper.countBinding("ak-1", UID)).thenReturn(1);

        service().unbindAccount(UID, "ak-1");

        verify(unbindExecutor).unbind(UID, "ak-1");
    }

    @Test
    void deletesSklandProfileThroughOwnerScopedUnbind() {
        when(bindingMapper.countBinding("ak-1", UID)).thenReturn(1);

        service().deleteProfile(UID, "ak-1", "skland", null);

        verify(unbindExecutor).unbind(UID, "ak-1");
        verifyNoInteractions(customOperatorService);
    }

    @Test
    void routesOtherSourcesAndLegacyUidToCustomProfileDeletion() {
        service().deleteProfile(UID, PROFILE, "Skland", null);
        service().deleteProfile(UID, null, null, PROFILE);

        verify(customOperatorService).deleteProfile(UID, PROFILE, "Skland");
        verify(customOperatorService).deleteProfile(UID, PROFILE, null);
        verifyNoInteractions(bindingMapper, unbindExecutor);
    }

    @Test
    void rejectsConflictingOrIncompleteDeleteTargets() {
        assertThatThrownBy(() -> service().deleteProfile(UID, "ak-1", "skland", PROFILE))
                .isInstanceOf(BusinessException.class).hasFieldOrPropertyWithValue("code", 10002);
        assertThatThrownBy(() -> service().deleteProfile(UID, "ak-1", null, null))
                .isInstanceOf(BusinessException.class).hasFieldOrPropertyWithValue("code", 10002);
        verifyNoInteractions(bindingMapper, unbindExecutor, customOperatorService);
    }

    @Test
    void exposesAccountProfileFieldsFromBinding() {
        AkAccountBinding binding = new AkAccountBinding();
        binding.setAkUid("ak-1");
        binding.setOwnerUid(UID);
        binding.setChannelName("官服");
        binding.setChannelMasterId("1001");
        binding.setNickName("管理员");
        binding.setUpdateTime(LocalDateTime.of(2026, 1, 2, 0, 0));
        when(bindingMapper.selectByOwnerOrderByUpdateTime(UID)).thenReturn(List.of(binding));

        List<AkAccountVO> accounts = service().listBoundAccounts(UID);

        assertThat(accounts).hasSize(1);
        assertThat(accounts.get(0).getChannelName()).isEqualTo("官服");
        assertThat(accounts.get(0).getChannelMasterId()).isEqualTo("1001");
        assertThat(accounts.get(0).getNickName()).isEqualTo("管理员");
    }

    @Test
    void normalizesMissingAccountProfileFieldsToEmptyStrings() {
        AkAccountBinding binding = new AkAccountBinding();
        binding.setAkUid("ak-1");
        binding.setOwnerUid(UID);
        when(bindingMapper.selectByOwnerOrderByUpdateTime(UID)).thenReturn(List.of(binding));

        List<AkAccountVO> accounts = service().listBoundAccounts(UID);

        assertThat(accounts).hasSize(1);
        assertThat(accounts.get(0).getChannelName()).isEmpty();
        assertThat(accounts.get(0).getChannelMasterId()).isEmpty();
        assertThat(accounts.get(0).getNickName()).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void passesAccountProfileFieldsToSaveExecutor() {
        ValueOperations<String, String> valueOperations = mock(ValueOperations.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.setIfAbsent(anyString(), anyString(), any(Duration.class))).thenReturn(true);

        AkPlayerInfoRequest playerInfo = new AkPlayerInfoRequest();
        playerInfo.setAkUid("ak-1");
        playerInfo.setChannelName("官服");
        playerInfo.setChannelMasterId("1001");
        playerInfo.setNickName("管理员");
        OperatorItemRequest operator = new OperatorItemRequest();
        operator.setId("char-1");
        OperatorSaveRequest request = new OperatorSaveRequest();
        request.setSource("skland");
        request.setPlayerInfo(playerInfo);
        request.setOperators(List.of(operator));
        when(saveExecutor.save(eq("ak-1"), eq(UID), anyList(), isNull(), isNull(), isNull(),
                eq("官服"), eq("1001"), eq("管理员"))).thenReturn(new OperatorSaveResultVO(1, 0, 0));

        OperatorSaveResultVO result = service().saveOperators(UID, request);

        assertThat(result).isNotNull();
        assertThat(result.getCreatedCount()).isEqualTo(1);
        verify(saveExecutor).save(eq("ak-1"), eq(UID),
                argThat(operators -> operators.size() == 1 && operators.get(0).getOwned() == 1),
                isNull(), isNull(), isNull(), eq("官服"), eq("1001"), eq("管理员"));
        verifyNoInteractions(customOperatorService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"custom", "third_party", "SKLAND"})
    void savesOtherSourcesToTheSelectedCustomProfile(String source) {
        var request = new OperatorSaveRequest();
        request.setSource(source);
        var subaccountInfo = new AkSubaccountInfoRequest();
        subaccountInfo.setSubaccountUid(PROFILE);
        request.setSubaccountInfo(subaccountInfo);
        var playerInfo = new AkPlayerInfoRequest();
        playerInfo.setAkUid("ak-1");
        request.setPlayerInfo(playerInfo);
        var operator = new OperatorItemRequest();
        operator.setId("char-1");
        request.setOperators(List.of(operator));
        var result = new OperatorSaveResultVO(0, 1, 0);
        when(customOperatorService.saveCustomOperators(UID, PROFILE, request.getOperators())).thenReturn(result);

        assertThat(service().saveOperators(UID, request)).isSameAs(result);

        verify(customOperatorService).saveCustomOperators(UID, PROFILE, request.getOperators());
        verifyNoInteractions(saveExecutor, stringRedisTemplate);
    }

    @Test
    void forwardsAccountProfileFieldsToBindingMapper() {
        when(operatorMapper.selectByAkUidAndIds(eq("ak-1"), anyList())).thenReturn(Collections.emptyList());
        AkOperatorSaveExecutor executor = new AkOperatorSaveExecutor(bindingMapper, operatorMapper,
                itemDataMapper, skinMapper,
                mock(com.orange.mapper.ak.AkPlayerInfoSnapshotMapper.class));
        AkOperatorState state = new AkOperatorState();
        state.setAkUid("ak-1");
        state.setOperatorId("char-1");

        executor.save("ak-1", UID, List.of(state), null, null, null, "官服", "1001", "管理员");
        executor.save("ak-1", UID, List.of(state), null, null, null, null, null, null);

        verify(bindingMapper).upsertBinding("ak-1", UID, "官服", "1001", "管理员");
        verify(bindingMapper).upsertBinding("ak-1", UID, null, null, null);
    }

    private AkAccountBindingCustom customProfile(LocalDateTime time) {
        AkAccountBindingCustom profile = new AkAccountBindingCustom();
        profile.setId(41L);
        profile.setOwnerUid(UID);
        profile.setSubaccountUid(PROFILE);
        profile.setSource("import");
        profile.setCreateTime(time);
        profile.setUpdateTime(time);
        return profile;
    }

    private AkAccountServiceImpl service() {
        return new AkAccountServiceImpl(bindingMapper, defaultSourceMapper, operatorMapper,
                itemDataMapper, skinMapper, customBindingMapper, customOperatorService, saveExecutor, unbindExecutor,
                stringRedisTemplate, new ObjectMapper());
    }
}
