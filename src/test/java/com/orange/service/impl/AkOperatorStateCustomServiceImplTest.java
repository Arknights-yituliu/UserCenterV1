package com.orange.service.impl;

import com.orange.common.exception.BusinessException;
import com.orange.common.util.RedisKeyUtil;
import com.orange.common.util.SignUtil;
import com.orange.entity.dto.akoperator.OperatorItemRequest;
import com.orange.entity.po.AkOperatorStateCustom;
import com.orange.entity.vo.akoperator.OperatorSaveResultVO;
import com.orange.entity.vo.akoperator.OperatorVO;
import com.orange.mapper.ak.AkOperatorStateCustomMapper;
import com.orange.mapper.ak.AkAccountBindingCustomMapper;
import com.orange.mapper.ak.AkDefaultSourceMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Answers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Duration;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AkOperatorStateCustomServiceImplTest {

    private static final long UID = 1001L;

    private static final String PROFILE = "1001_1";

    @Mock
    private AkAccountBindingCustomMapper customBindingMapper;
    @Mock
    private AkDefaultSourceMapper defaults;
    @Mock
    private AkOperatorStateCustomMapper customOperatorMapper;

    @Mock
    private AkOperatorStateCustomSaveExecutor saveExecutor;

    @Mock(answer = Answers.RETURNS_DEEP_STUBS)
    private StringRedisTemplate redis;

    @Test
    void listsCustomOperatorsWithOwnedAndZeroDefaults() {
        AkOperatorStateCustom row = new AkOperatorStateCustom();
        row.setId(9L);
        row.setSubaccountUid(PROFILE);
        row.setOperatorId("char_002_amiya");
        row.setOwned(1);
        row.setRarity(null);
        when(customBindingMapper.findSource(UID, PROFILE)).thenReturn("custom");
        when(customOperatorMapper.selectBySubaccountUid(PROFILE)).thenReturn(Collections.singletonList(row));

        List<OperatorVO> result = service().listCustomOperators(UID, PROFILE, "custom");

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getId()).isEqualTo("char_002_amiya");
        assertThat(result.get(0).getRecordId()).isEqualTo(9L);
        assertThat(result.get(0).getOwned()).isEqualTo(1);
        assertThat(result.get(0).getRarity()).isZero();
        verify(customOperatorMapper).selectBySubaccountUid(PROFILE);
    }

    @Test
    void filtersOutUnownedOperatorsWhenListing() {
        AkOperatorStateCustom owned = new AkOperatorStateCustom();
        owned.setId(9L);
        owned.setSubaccountUid(PROFILE);
        owned.setOperatorId("char_002_amiya");
        owned.setOwned(1);
        AkOperatorStateCustom unowned = new AkOperatorStateCustom();
        unowned.setId(10L);
        unowned.setSubaccountUid(PROFILE);
        unowned.setOperatorId("char_003_kalts");
        unowned.setOwned(0);
        when(customBindingMapper.findSource(UID, PROFILE)).thenReturn("custom");
        when(customOperatorMapper.selectBySubaccountUid(PROFILE)).thenReturn(List.of(owned, unowned));

        List<OperatorVO> result = service().listCustomOperators(UID, PROFILE, "custom");

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getId()).isEqualTo("char_002_amiya");
        assertThat(result.get(0).getOwned()).isEqualTo(1);
    }

    @Test
    void normalizesMissingValuesToZeroBeforeSave() {
        when(saveExecutor.save(eq(UID), eq(PROFILE), org.mockito.ArgumentMatchers.anyList()))
                .thenReturn(new OperatorSaveResultVO(1, 0, 0));

        OperatorItemRequest item = new OperatorItemRequest();
        item.setId("char_002_amiya");
        OperatorSaveResultVO result = service().saveCustomOperators(UID, PROFILE, List.of(item));

        ArgumentCaptor<List<AkOperatorStateCustom>> captor = ArgumentCaptor.forClass(List.class);
        verify(saveExecutor).save(eq(UID), eq(PROFILE), captor.capture());
        AkOperatorStateCustom record = captor.getValue().get(0);
        assertThat(record.getOperatorId()).isEqualTo("char_002_amiya");
        assertThat(record.getOwned()).isZero();
        assertThat(record.getLevel()).isZero();
        assertThat(result.getCreatedCount()).isEqualTo(1);
    }

    @Test
    void rejectsDuplicateOperatorIdInSameRequest() {
        OperatorItemRequest first = new OperatorItemRequest();
        first.setId("char_002_amiya");
        OperatorItemRequest second = new OperatorItemRequest();
        second.setId("char_002_amiya");
        assertThatThrownBy(() -> service().saveCustomOperators(UID, PROFILE, List.of(first, second)))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 10002);
    }

    @Test
    void createsProfilesWithSingleDigitSuffixes() {
        allowProfileRequests();
        for (String value : List.of("1001_0", "1001_2", "1001_9")) {
            service().createProfile(UID, value, null, null);
            verify(customBindingMapper).insert(argThat(binding -> UID == binding.getOwnerUid()
                    && value.equals(binding.getSubaccountUid()) && "custom".equals(binding.getSource())));
        }
    }

    @Test
    void rejectsInvalidIdentifiersBeforeAccessingStorage() {
        for (String value : List.of("1001", "1001_", "1001_1_2", "1001_ 1", "1001_1　", "1001_1\t2")) {
            assertThatThrownBy(() -> service().createProfile(UID, value, null, null))
                    .isInstanceOf(BusinessException.class).hasFieldOrPropertyWithValue("code", 10002);
        }
        for (String value : List.of("10012_1", "01001_1")) {
            assertThatThrownBy(() -> service().createProfile(UID, value, null, null))
                    .isInstanceOf(BusinessException.class).hasFieldOrPropertyWithValue("code", 80008);
            assertThatThrownBy(() -> service().saveCustomOperators(UID, value, List.of()))
                    .isInstanceOf(BusinessException.class).hasFieldOrPropertyWithValue("code", 80008);
            assertThatThrownBy(() -> service().deleteProfile(UID, value, null)).isInstanceOf(BusinessException.class);
            assertThatThrownBy(() -> service().listCustomOperators(UID, value, "custom"))
                    .isInstanceOf(BusinessException.class).hasFieldOrPropertyWithValue("code", 80008);
        }
        org.mockito.Mockito.verifyNoInteractions(customBindingMapper, defaults, customOperatorMapper, saveExecutor);
    }

    @Test
    void rejectsNonDigitSuffixesForMissingProfiles() {
        allowProfileRequests();
        for (String value : List.of("1001_主号", "1001_1a", "1001_９", "1001_-1",
                "1001_00", "1001_01", "1001_10", "1001_99", "1001_100")) {
            assertThatThrownBy(() -> service().createProfile(UID, value, null, null))
                    .isInstanceOf(BusinessException.class).hasFieldOrPropertyWithValue("code", 10002);
            verify(customBindingMapper).findByOwnerAndSubaccountUid(UID, value);
        }
        org.mockito.Mockito.verifyNoMoreInteractions(customBindingMapper);
    }

    @Test
    void rejectsCreateWhenTheRateLimiterIsUnavailable() {
        String key = RedisKeyUtil.rate("ak-profile-create", SignUtil.sha256(PROFILE));
        when(redis.opsForValue().setIfAbsent(key, "1", Duration.ofSeconds(10)))
                .thenThrow(new RedisConnectionFailureException("Redis connection lost"));

        assertThatThrownBy(() -> service().createProfile(UID, PROFILE, null, null))
                .isInstanceOf(BusinessException.class).hasFieldOrPropertyWithValue("code", 40003);
        verifyNoInteractions(customBindingMapper);
    }

    @Test
    void rejectsMismatchedPlatformSourceBeforeLoadingOperators() {
        when(customBindingMapper.findSource(UID, PROFILE)).thenReturn("third_party");

        assertThatThrownBy(() -> service().listCustomOperators(UID, PROFILE, "custom"))
                .isInstanceOf(BusinessException.class).hasFieldOrPropertyWithValue("code", 10002);

        org.mockito.Mockito.verifyNoInteractions(customOperatorMapper);
    }

    private void allowProfileRequests() {
        when(redis.opsForValue().setIfAbsent(anyString(), eq("1"), eq(Duration.ofSeconds(10)))).thenReturn(true);
    }

    private AkOperatorStateCustomServiceImpl service() {
        return new AkOperatorStateCustomServiceImpl(customOperatorMapper, saveExecutor, customBindingMapper, defaults,
                redis, org.mockito.Mockito.mock(com.orange.service.PatService.class));
    }
}
