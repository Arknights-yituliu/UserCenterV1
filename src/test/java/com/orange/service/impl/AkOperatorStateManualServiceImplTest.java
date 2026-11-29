package com.orange.service.impl;

import com.orange.common.exception.BusinessException;
import com.orange.entity.dto.akoperator.OperatorStateManualSaveRequest;
import com.orange.entity.dto.akoperator.OperatorItemRequest;
import com.orange.entity.po.AkOperatorStateManual;
import com.orange.entity.vo.akoperator.OperatorSaveResultVO;
import com.orange.entity.vo.akoperator.OperatorVO;
import com.orange.mapper.ak.AkOperatorStateManualMapper;
import com.orange.mapper.ak.AkAccountBindingManualMapper;
import com.orange.mapper.ak.AkDefaultSourceMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AkOperatorStateManualServiceImplTest {

    private static final long UID = 1001L;

    private static final String PROFILE = "1001_1";

    @Mock
    private AkAccountBindingManualMapper manualBindingMapper;
    @Mock
    private AkDefaultSourceMapper defaults;
    @Mock
    private AkOperatorStateManualMapper manualMapper;

    @Mock
    private AkOperatorStateManualSaveExecutor saveExecutor;

    @Test
    void listsManualOperatorsWithOwnedAndZeroDefaults() {
        AkOperatorStateManual row = new AkOperatorStateManual();
        row.setId(9L);
        row.setSubaccountUid(PROFILE);
        row.setOperatorId("char_002_amiya");
        row.setOwned(1);
        row.setRarity(null);
        when(manualBindingMapper.findId(UID, PROFILE)).thenReturn(41L);
        when(manualMapper.selectBySubaccountUid(PROFILE)).thenReturn(Collections.singletonList(row));

        List<OperatorVO> result = service().listManualOperators(UID, PROFILE);

        assertThat(result).hasSize(1);
        assertThat(result.get(0).getId()).isEqualTo("char_002_amiya");
        assertThat(result.get(0).getRecordId()).isEqualTo(9L);
        assertThat(result.get(0).getOwned()).isEqualTo(1);
        assertThat(result.get(0).getRarity()).isZero();
        verify(manualMapper).selectBySubaccountUid(PROFILE);
    }

    @Test
    void filtersOutUnownedOperatorsWhenListing() {
        AkOperatorStateManual owned = new AkOperatorStateManual();
        owned.setId(9L);
        owned.setSubaccountUid(PROFILE);
        owned.setOperatorId("char_002_amiya");
        owned.setOwned(1);
        AkOperatorStateManual unowned = new AkOperatorStateManual();
        unowned.setId(10L);
        unowned.setSubaccountUid(PROFILE);
        unowned.setOperatorId("char_003_kalts");
        unowned.setOwned(0);
        when(manualBindingMapper.findId(UID, PROFILE)).thenReturn(41L);
        when(manualMapper.selectBySubaccountUid(PROFILE)).thenReturn(List.of(owned, unowned));

        List<OperatorVO> result = service().listManualOperators(UID, PROFILE);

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
        item.setOwned(1);
        OperatorStateManualSaveRequest request = new OperatorStateManualSaveRequest();
        request.setSubaccountUid(PROFILE);
        request.setOperators(Collections.singletonList(item));

        OperatorSaveResultVO result = service().saveManualOperators(UID, request);

        ArgumentCaptor<List<AkOperatorStateManual>> captor = ArgumentCaptor.forClass(List.class);
        verify(saveExecutor).save(eq(UID), eq(PROFILE), captor.capture());
        AkOperatorStateManual record = captor.getValue().get(0);
        assertThat(record.getOperatorId()).isEqualTo("char_002_amiya");
        assertThat(record.getOwned()).isEqualTo(1);
        assertThat(record.getLevel()).isZero();
        assertThat(result.getCreatedCount()).isEqualTo(1);
    }

    @Test
    void rejectsDuplicateOperatorIdInSameRequest() {
        OperatorItemRequest first = new OperatorItemRequest();
        first.setId("char_002_amiya");
        OperatorItemRequest second = new OperatorItemRequest();
        second.setId("char_002_amiya");
        OperatorStateManualSaveRequest request = new OperatorStateManualSaveRequest();
        request.setSubaccountUid(PROFILE);
        request.setOperators(List.of(first, second));

        assertThatThrownBy(() -> service().saveManualOperators(UID, request))
                .isInstanceOf(BusinessException.class)
                .hasFieldOrPropertyWithValue("code", 10002);
    }

    @Test
    void createsProfilesWithSingleDigitSuffixes() {
        for (String value : List.of("1001_0", "1001_2", "1001_9")) {
            service().createProfile(UID, value, null, null);
            verify(manualBindingMapper).insert(argThat(binding -> UID == binding.getOwnerUid()
                    && value.equals(binding.getSubaccountUid()) && "manual".equals(binding.getSource())));
        }
    }

    @Test
    void rejectsInvalidIdentifiersBeforeAccessingStorage() {
        for (String value : List.of("1001", "1001_", "1001_1_2", "1001_ 1", "1001_1　",
                "1001_1\t2", "1001_主号", "1001_1a", "1001_９", "1001_-1",
                "1001_00", "1001_01", "1001_10", "1001_99", "1001_100")) {
            assertThatThrownBy(() -> service().createProfile(UID, value, null, null))
                    .isInstanceOf(BusinessException.class).hasFieldOrPropertyWithValue("code", 10002);
        }
        OperatorStateManualSaveRequest request = new OperatorStateManualSaveRequest();
        for (String value : List.of("10012_1", "01001_1")) {
            request.setSubaccountUid(value);
            assertThatThrownBy(() -> service().saveManualOperators(UID, request))
                    .isInstanceOf(BusinessException.class).hasFieldOrPropertyWithValue("code", 80008);
            assertThatThrownBy(() -> service().deleteProfile(UID, value)).isInstanceOf(BusinessException.class);
            assertThatThrownBy(() -> service().listManualOperators(UID, value)).isInstanceOf(BusinessException.class);
        }
        org.mockito.Mockito.verifyNoInteractions(manualBindingMapper, defaults, manualMapper, saveExecutor);
    }

    private AkOperatorStateManualServiceImpl service() {
        return new AkOperatorStateManualServiceImpl(manualMapper, saveExecutor, manualBindingMapper, defaults);
    }
}
