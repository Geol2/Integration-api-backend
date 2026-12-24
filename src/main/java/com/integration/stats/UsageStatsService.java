package com.integration.stats;

import com.integration.domain.ScreenDaily;
import com.integration.repository.ScreenDailyRepository;
import jakarta.persistence.EntityManager;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 운영 통계 — 개인을 추적하지 않는 숫자만.
 *
 * <ul>
 *   <li><b>기능별 사용</b>: 기존 데이터(할 일·일기·메모·습관…)에서 "최근 N일 안에 그 기능을 쓴 사람 수"와
 *       전체 건수만 셉니다. 내용(제목·본문)은 읽지 않습니다.</li>
 *   <li><b>화면 방문</b>: 앱이 화면을 열 때 보내는 화면 이름을 날짜·화면별로 더하기만 합니다.
 *       같은 날 같은 화면을 여러 번 연 사람을 한 명으로 세려고, 사용자 id를 <i>하루짜리 무작위 값(메모리에만)</i>과
 *       섞은 해시를 그날 하루만 메모리에 들고 있습니다. 서버가 재시작되면 그날 방문자 수가 조금 더 세질 수 있지만,
 *       DB에는 누가 무엇을 봤는지가 절대 남지 않습니다.</li>
 * </ul>
 */
@Service
public class UsageStatsService {

    /** 앱이 보낼 수 있는 화면 이름(그 밖의 값은 버림 — 아무 문자열이나 쌓이지 않게) */
    public static final Map<String, String> SCREENS = new LinkedHashMap<>();
    static {
        SCREENS.put("home", "메인");
        SCREENS.put("settings", "설정");
        SCREENS.put("diary", "일기");
        SCREENS.put("habits", "습관 관리");
        SCREENS.put("search", "검색");
        SCREENS.put("music", "음악");
        SCREENS.put("meeting", "회의 녹음");
        SCREENS.put("pdf", "PDF 번역");
        SCREENS.put("notice", "공지");
        SCREENS.put("universe", "우주 탐험");
        SCREENS.put("flight", "우주선 비행");
        SCREENS.put("galaxy3d", "3D 은하");
        SCREENS.put("multiverse", "멀티버스");
        SCREENS.put("game", "달빛 원정(게임)");
        SCREENS.put("g2", "G2 안경 앱");
    }
    private static final int KEEP_DAYS = 180;

    private final ScreenDailyRepository screens;
    private final EntityManager em;
    private final ZoneId zone;

    // 오늘 날짜 → (하루짜리 무작위 값, 화면별로 이미 센 사람)
    private volatile String seenDay = "";
    private volatile byte[] daySalt = new byte[0];
    private final Map<String, Set<String>> seen = new ConcurrentHashMap<>();
    private final SecureRandom rnd = new SecureRandom();

    public UsageStatsService(ScreenDailyRepository screens, EntityManager em,
                             @Value("${app.push.zone:Asia/Seoul}") String zone) {
        this.screens = screens;
        this.em = em;
        this.zone = ZoneId.of(zone);
    }

    private String today() { return LocalDate.now(zone).toString(); }

    /** 화면 한 번 열림. 모르는 화면 이름이면 무시합니다. */
    @Transactional
    public synchronized void recordScreen(Long userId, String screen) {
        if (screen == null || !SCREENS.containsKey(screen)) return;
        String day = today();
        if (!day.equals(seenDay)) { // 날이 바뀌면 어제 들고 있던 식별값은 전부 버리고 새 무작위 값
            seen.clear();
            byte[] s = new byte[16]; rnd.nextBytes(s); daySalt = s; seenDay = day;
        }
        boolean firstToday = seen.computeIfAbsent(screen, k -> ConcurrentHashMap.newKeySet()).add(blind(userId));
        ScreenDaily row = screens.findByDateKeyAndScreen(day, screen).orElseGet(() -> {
            ScreenDaily r = new ScreenDaily(); r.setDateKey(day); r.setScreen(screen); return r;
        });
        row.setViews(row.getViews() + 1);
        if (firstToday) row.setVisitors(row.getVisitors() + 1);
        screens.save(row);
    }

    private String blind(Long userId) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(daySalt);
            md.update(String.valueOf(userId).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(md.digest(), 0, 12);
        } catch (Exception e) {
            return String.valueOf(Objects.hashCode(userId));
        }
    }

    /** 오래된 화면 통계 정리(매일 새벽 4시 10분) */
    @Scheduled(cron = "0 10 4 * * *")
    @Transactional
    public void purge() {
        screens.deleteOlderThan(LocalDate.now(zone).minusDays(KEEP_DAYS).toString());
    }

    // ── 관리자 화면용 집계 ──
    public record Feature(String key, String label, long users7, long users30, long usersAll, long items) {}
    public record ScreenRow(String screen, String label, long views, long visitors) {}
    public record DayRow(String date, long views, long visitors) {}
    public record Report(int days, long usersTotal, long loggedIn7, long loggedIn30, long joined7,
                         List<Feature> features, List<ScreenRow> screens, List<DayRow> daily) {}

    private long one(String jpql, Object... params) {
        var q = em.createQuery(jpql, Long.class);
        for (int i = 0; i < params.length; i += 2) q.setParameter((String) params[i], params[i + 1]);
        Long v = q.getSingleResult();
        return v == null ? 0 : v;
    }

    /** dateKey(브라우저 날짜) 기준 기능 — "그 날짜에 기록이 있는 사람" */
    private Feature byDateKey(String key, String label, String entity) {
        String d7 = LocalDate.now(zone).minusDays(6).toString(), d30 = LocalDate.now(zone).minusDays(29).toString();
        return new Feature(key, label,
                one("select count(distinct e.userId) from " + entity + " e where e.dateKey >= :d", "d", d7),
                one("select count(distinct e.userId) from " + entity + " e where e.dateKey >= :d", "d", d30),
                one("select count(distinct e.userId) from " + entity + " e"),
                one("select count(e) from " + entity + " e"));
    }

    /** 밀리초 ts 기준 기능 */
    private Feature byTs(String key, String label, String entity) {
        long now = System.currentTimeMillis(), t7 = now - 7L * 86400000, t30 = now - 30L * 86400000;
        return new Feature(key, label,
                one("select count(distinct e.userId) from " + entity + " e where e.ts >= :t", "t", t7),
                one("select count(distinct e.userId) from " + entity + " e where e.ts >= :t", "t", t30),
                one("select count(distinct e.userId) from " + entity + " e"),
                one("select count(e) from " + entity + " e"));
    }

    /** Instant 필드 기준 기능 */
    private Feature byInstant(String key, String label, String entity, String field) {
        Instant now = Instant.now(), t7 = now.minus(7, ChronoUnit.DAYS), t30 = now.minus(30, ChronoUnit.DAYS);
        return new Feature(key, label,
                one("select count(distinct e.userId) from " + entity + " e where e." + field + " >= :t", "t", t7),
                one("select count(distinct e.userId) from " + entity + " e where e." + field + " >= :t", "t", t30),
                one("select count(distinct e.userId) from " + entity + " e"),
                one("select count(e) from " + entity + " e"));
    }

    @Transactional(readOnly = true)
    public Report report(int days) {
        days = Math.max(1, Math.min(KEEP_DAYS, days));
        Instant now = Instant.now();
        long total = one("select count(u) from User u");
        long in7 = one("select count(u) from User u where u.lastLoginAt >= :t", "t", now.minus(7, ChronoUnit.DAYS));
        long in30 = one("select count(u) from User u where u.lastLoginAt >= :t", "t", now.minus(30, ChronoUnit.DAYS));
        long j7 = one("select count(u) from User u where u.createdAt >= :t", "t", now.minus(7, ChronoUnit.DAYS));

        List<Feature> f = new ArrayList<>();
        f.add(byDateKey("todo", "할 일", "Todo"));
        f.add(byDateKey("diary", "일기", "Diary"));
        f.add(byTs("note", "메모", "Note"));
        f.add(byInstant("habit", "습관 체크", "HabitLog", "createdAt"));
        f.add(byInstant("ai", "AI 대화", "AiConversation", "updatedAt"));
        f.add(byTs("music", "음악 목록", "Track"));
        f.add(byInstant("push", "알림 켬", "PushSubscription", "createdAt"));
        f.add(byInstant("device", "안경·기기 연결", "DeviceToken", "lastUsedAt"));

        String since = LocalDate.now(zone).minusDays(days - 1).toString();
        Map<String, long[]> perScreen = new LinkedHashMap<>();
        Map<String, long[]> perDay = new TreeMap<>();
        for (ScreenDaily r : screens.findByDateKeyGreaterThanEqualOrderByDateKeyAsc(since)) {
            long[] a = perScreen.computeIfAbsent(r.getScreen(), k -> new long[2]); a[0] += r.getViews(); a[1] += r.getVisitors();
            long[] b = perDay.computeIfAbsent(r.getDateKey(), k -> new long[2]); b[0] += r.getViews(); b[1] = Math.max(b[1], r.getVisitors());
        }
        List<ScreenRow> sr = perScreen.entrySet().stream()
                .map(e -> new ScreenRow(e.getKey(), SCREENS.getOrDefault(e.getKey(), e.getKey()), e.getValue()[0], e.getValue()[1]))
                .sorted(Comparator.comparingLong(ScreenRow::views).reversed()).toList();
        List<DayRow> dr = perDay.entrySet().stream().map(e -> new DayRow(e.getKey(), e.getValue()[0], e.getValue()[1])).toList();
        return new Report(days, total, in7, in30, j7, f, sr, dr);
    }
}
