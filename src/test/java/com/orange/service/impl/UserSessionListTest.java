package com.orange.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.orange.common.util.RedisKeyUtil;
import com.orange.entity.vo.SessionVO;
import com.orange.mapper.user.UserInfoMapper;
import com.orange.service.EmailCodeService;
import com.orange.service.RevokeService;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.Collections;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class UserSessionListTest {
    @Test
    @SuppressWarnings("unchecked")
    void batchesScanWithoutMixingUpExpiredCorruptOrOtherUsersSessions() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        Cursor<String> cursor = mock(Cursor.class);
        List<String> keys = IntStream.range(0, 104).mapToObj(i -> RedisKeyUtil.token("s" + i)).toList();
        var iterator = keys.iterator();
        when(redis.scan(any(ScanOptions.class))).thenReturn(cursor);
        when(cursor.hasNext()).thenAnswer(call -> iterator.hasNext());
        when(cursor.next()).thenAnswer(call -> iterator.next());
        when(redis.opsForValue()).thenReturn(values);
        when(values.multiGet(keys.subList(0, 100))).thenReturn(Collections.nCopies(100, null));
        when(values.multiGet(keys.subList(100, 104))).thenReturn(List.of(
                "{\"uid\":9}", "bad json", "{\"uid\":10}", "{\"uid\":9,\"clientId\":\"web\"}"));
        UserServiceImpl service = new UserServiceImpl(mock(UserInfoMapper.class), mock(EmailCodeService.class),
                mock(RevokeService.class), redis, new ObjectMapper());

        List<SessionVO> sessions = service.listSessions(9L);

        assertThat(sessions).extracting(SessionVO::getToken).containsExactly("s100", "s103");
        assertThat(sessions.get(1).getClientId()).isEqualTo("web");
        verify(values, times(2)).multiGet(anyList());
        verify(cursor).close();
    }
}
