package com.orange.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EfIncomeSyncTest {
    @Test
    void customerCenterRequestAndResponse() throws Exception {
        var request = EfIncomeSync.buildRequest("{}", "test", "role");
        var headers = request.headers();
        assertEquals("POST", request.method());
        assertEquals("https://customer-service.hypergryph.com", headers.firstValue("Origin").orElseThrow());
        assertEquals("https://customer-service.hypergryph.com/app/endfield/gamelogs",
                headers.firstValue("Referer").orElseThrow());
        assertTrue(headers.firstValue("User-Agent").isPresent());
        assertEquals("1", headers.firstValue("x-role-server-id").orElseThrow());
        var json = new ObjectMapper();
        for (String body : new String[]{"{\"list\":[]}", "{\"code\":0,\"data\":{\"list\":[]}}"}) {
            var page = EfIncomeSync.parse(json.readTree(body), "stone");
            assertTrue(page.rows().isEmpty());
            assertEquals("", page.next());
        }
    }

    @Test
    void diagnosticsOnlyIncludeSafeMetadata() throws Exception {
        var json = new ObjectMapper();
        String[][] cases = {
                {"{\"status\":401,\"msg\":\"private\"}", "响应 list 类型异常 MISSING，父节点 OBJECT status=401"},
                {"{\"status\":\"private\",\"data\":null}", "响应 data.list 类型异常 MISSING，父节点 NULL"},
                {"{\"code\":1001,\"message\":\"private\"}", "上游 code=1001"},
                {"{\"code\":\"private\"}", "上游 code 格式异常"},
                {"{\"data\":{}}", "响应 data.list 类型异常 MISSING，父节点 OBJECT"},
                {"{\"list\":[],\"hasNext\":true}", "hasNext 为真但流水为空"},
                {"{\"list\":[{\"seqId\":\"private\",\"changeTime\":1,\"changeNum\":2}]}",
                        "本批第 1 条 changeType 无效，类型 MISSING"}
        };
        for (String[] input : cases) {
            var root = json.readTree(input[0]);
            var error = assertThrows(IllegalArgumentException.class, () -> EfIncomeSync.parse(root, "stone"));
            assertEquals(input[1], error.getMessage());
        }
    }

    @Test
    void cursorAndSignedAmounts() throws Exception {
        var json = new ObjectMapper();
        var page = EfIncomeSync.parse(json.readTree("""
            {"code":0,"data":{"hasNext":true,"list":[
            {"seqId":"01","changeType":1,"changeTime":"1800000000","changeNum":"50","changeReason":13},
            {"seqId":"9876543210987654321","changeType":2,"changeTime":1800000000000,"changeNum":20}]}}
            """), "jade");
        assertEquals("9876543210987654321", page.next());
        assertEquals(50L, page.rows().get(0).amount());
        assertEquals(-20L, page.rows().get(1).amount());
        assertEquals(page.rows().get(0).time(), page.rows().get(1).time());
        assertThrows(IllegalArgumentException.class, () -> EfIncomeSync.parse(json.readTree("{\"code\":1}"), "jade"));
    }
}
