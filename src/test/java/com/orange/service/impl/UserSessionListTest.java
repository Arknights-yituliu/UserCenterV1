package com.orange.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.orange.common.exception.BusinessException;
import com.orange.common.util.RedisKeyUtil;
import com.orange.common.util.SignUtil;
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
import java.util.Set;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class UserSessionListTest {
    @Test
    @SuppressWarnings("unchecked")
    void batchesScanWithoutMixingUpExpiredCorruptOrOtherUsersSessions() throws Exception {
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

        List<SessionVO> sessions = service.listSessions(9L, "s100");

        assertThat(sessions).extracting(SessionVO::isCurrent).containsExactly(true, false);
        assertThat(sessions).extracting(SessionVO::getSessionId).doesNotHaveDuplicates()
                .allMatch(id -> id.matches("sid_[0-9a-f]{64}"));
        assertThat(new ObjectMapper().writeValueAsString(sessions)).doesNotContain("token", "s100", "s103");
        assertThat(sessions.get(1).getClientId()).isEqualTo("web");
        verify(values, times(2)).multiGet(anyList());
        verify(cursor).close();

        String target = sessions.get(1).getSessionId();
        assertThatThrownBy(() -> service.kickSession(9L, sessions.get(0).getSessionId(), "s100"))
                .isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> service.kickSession(9L, "s103", "s100")).isInstanceOf(BusinessException.class);
        var index = mock(org.springframework.data.redis.core.SetOperations.class);
        when(redis.opsForSet()).thenReturn(index);
        when(index.members(RedisKeyUtil.uidSession(9L))).thenReturn(Set.of("s103"));
        when(values.get(RedisKeyUtil.token("s103"))).thenReturn("{\"uid\":10}", "{\"uid\":9}");
        assertThatThrownBy(() -> service.kickSession(9L, target, "s100")).isInstanceOf(BusinessException.class);
        verify(redis, never()).delete(anyString());
        service.kickSession(9L, target, "s100");
        verify(redis).delete(RedisKeyUtil.token("s103"));
        verify(index).remove(RedisKeyUtil.uidSession(9L), "s103");
        verify(redis).scan(any(ScanOptions.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void legacySessionWithoutIndexIsStillRevocable() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class, RETURNS_DEEP_STUBS);
        Cursor<String> cursor = mock(Cursor.class);
        when(redis.scan(any(ScanOptions.class))).thenReturn(cursor);
        when(cursor.hasNext()).thenReturn(true, false);
        when(cursor.next()).thenReturn(RedisKeyUtil.token("old"));
        when(redis.opsForValue().get(RedisKeyUtil.token("old"))).thenReturn("{\"uid\":9}");
        var service = new UserServiceImpl(mock(UserInfoMapper.class), mock(EmailCodeService.class),
                mock(RevokeService.class), redis, new ObjectMapper());
        service.kickSession(9L, "sid_" + SignUtil.sha256("tcl:session:9:old"), "current");
        verify(redis).delete(RedisKeyUtil.token("old"));
        verify(cursor).close();
    }
}
