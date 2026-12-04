package com.integration.ai;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class InterpretFeedServiceTest {

    @Test
    void 올린_문장을_순서대로_after_이후만_돌려준다() {
        var f = new InterpretFeedService();
        f.addLine(1L, "Hello there.", "안녕하세요.");
        long s2 = f.addLine(1L, "How are you?", "잘 지내요?");
        var all = f.since(1L, 0);
        assertEquals(2, all.lines().size());
        assertTrue(all.active());
        var after = f.since(1L, s2 - 1);
        assertEquals(1, after.lines().size());
        assertEquals("How are you?", after.lines().get(0).original());
        assertEquals(s2, after.lastSeq());
    }

    @Test
    void 사용자별로_나뉘고_멈추면_꺼짐() {
        var f = new InterpretFeedService();
        f.setLive(1L, "I think");
        assertEquals("I think", f.since(1L, 0).live());
        assertTrue(f.since(2L, 0).lines().isEmpty());
        assertFalse(f.since(2L, 0).active());
        f.setLive(1L, "", 3);
        assertEquals(3, f.since(1L, 0).level());
        assertTrue(f.since(1L, 0).active());
        f.stop(1L);
        assertEquals(0, f.since(1L, 0).level());
        assertFalse(f.since(1L, 0).active());
        assertEquals("", f.since(1L, 0).live());
    }

    @Test
    void 최근_300문장만_유지() {
        var f = new InterpretFeedService();
        for (int i = 0; i < 310; i++) f.addLine(7L, "s" + i, "");
        var feed = f.since(7L, 0);
        assertEquals(50, feed.lines().size()); // 한 번에 최대 50개
        assertEquals("s309", feed.lines().get(49).original());
        assertEquals(310, feed.lastSeq());
    }
}
