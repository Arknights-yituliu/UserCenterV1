package com.orange.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EfIncomeSyncTest {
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
