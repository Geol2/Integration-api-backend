package com.integration.ai;

import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * PC 소리 통역 중계: PC 웹이 받아 적고 번역한 문장을 올리면, 안경이 1초마다 가져가 보여 줍니다.
 * 메모리에만 두고(서버를 재시작하면 사라짐), 사용자별 최근 300문장만 유지합니다.
 */
@Service
public class InterpretFeedService {

    static final int KEEP = 300;
    /** 이 시간 안에 PC가 무언가 보냈으면 '켜짐'으로 봅니다. */
    static final long ACTIVE_MS = 15_000;

    public record Line(long seq, String original, String korean) {}

    /** level: PC에 들어오는 소리 크기(0~5) — 글자가 없어도 연결·소리를 안경에서 확인할 수 있게 */
    public record Feed(List<Line> lines, String live, boolean active, long lastSeq, int level, String session) {}

    private static final class State {
        final List<Line> lines = new ArrayList<>();
        long seq = 0;
        String live = "";
        int level = 0;
        String session = null; // PC가 쓰는 통역 기록 세션(안경이 요점·추천을 같은 기록에 남기도록)
        long touchedAt = 0;
        boolean stopped = true;
    }

    private final Map<Long, State> byUser = new ConcurrentHashMap<>();

    private State state(Long userId) { return byUser.computeIfAbsent(userId, k -> new State()); }

    public long addLine(Long userId, String original, String korean) {
        State s = state(userId);
        synchronized (s) {
            Line l = new Line(++s.seq, original, korean == null ? "" : korean);
            s.lines.add(l);
            if (s.lines.size() > KEEP) s.lines.subList(0, s.lines.size() - KEEP).clear();
            s.live = "";
            touch(s);
            return l.seq();
        }
    }

    public void setLive(Long userId, String text) { setLive(userId, text, null, null); }

    public void setLive(Long userId, String text, Integer level) { setLive(userId, text, level, null); }

    public void setLive(Long userId, String text, Integer level, String session) {
        State s = state(userId);
        synchronized (s) {
            s.live = text == null ? "" : text;
            if (session != null && !session.isBlank()) s.session = session;
            if (level != null) s.level = Math.max(0, Math.min(5, level));
            touch(s);
        }
    }

    public void stop(Long userId) {
        State s = state(userId);
        synchronized (s) { s.stopped = true; s.live = ""; s.level = 0; }
    }

    /** after 보다 뒤에 생긴 문장(최대 50개)과 지금 들리는 말. */
    public Feed since(Long userId, long after) {
        State s = state(userId);
        synchronized (s) {
            List<Line> out = s.lines.stream().filter(l -> l.seq() > after).toList();
            if (out.size() > 50) out = out.subList(out.size() - 50, out.size());
            boolean active = !s.stopped && now() - s.touchedAt < ACTIVE_MS;
            return new Feed(List.copyOf(out), active ? s.live : "", active, s.seq, active ? s.level : 0, s.session);
        }
    }

    private void touch(State s) { s.touchedAt = now(); s.stopped = false; }

    long now() { return Instant.now().toEpochMilli(); }
}
