package com.integration.calendar;

import com.integration.domain.CalendarFeed;
import com.integration.domain.Todo;
import com.integration.repository.CalendarFeedRepository;
import com.integration.repository.TodoRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * 외부 캘린더 → 할 일.
 * 기간: 오늘 기준 3일 전 ~ 60일 뒤. 같은 일정(UID+날짜)은 같은 할 일을 고쳐 씀(제목·날짜·시간·장소는 캘린더 쪽이 이김, 완료 체크는 유지).
 * 캘린더에서 사라진 일정은 기간 안이고 아직 안 한 것만 지움(완료한 건 기록으로 남김).
 */
@Service
public class CalendarSyncService {
    private static final Logger log = LoggerFactory.getLogger(CalendarSyncService.class);
    private static final int PAST_DAYS = 3, FUTURE_DAYS = 60, MAX_PER_FEED = 800;

    private final CalendarFeedRepository feeds;
    private final TodoRepository todos;
    private final CalendarCrypto crypto;
    private final TransactionTemplate tx;
    private final ZoneId zone;

    public CalendarSyncService(CalendarFeedRepository feeds, TodoRepository todos, CalendarCrypto crypto,
                               TransactionTemplate tx, @Value("${app.push.zone:Asia/Seoul}") String zone) {
        this.feeds = feeds; this.todos = todos; this.crypto = crypto; this.tx = tx; this.zone = ZoneId.of(zone);
    }

    public record Result(int count, String error) {}

    /** 하나 동기화. 네트워크는 트랜잭션 밖에서, 할 일 고치기만 트랜잭션 안에서 */
    public Result sync(CalendarFeed feed) {
        LocalDate today = LocalDate.now(zone), from = today.minusDays(PAST_DAYS), to = today.plusDays(FUTURE_DAYS);
        List<Ics.Occurrence> occ;
        try {
            String body = SafeFetch.get(crypto.decrypt(feed.getUrlCipher()));
            occ = Ics.expand(body, from, to, zone);
            if (occ.size() > MAX_PER_FEED) occ = occ.subList(0, MAX_PER_FEED);
        } catch (SafeFetch.Blocked e) {
            return record(feed, -1, e.getMessage());
        } catch (Exception e) {
            log.info("캘린더 {} 가져오기 실패: {}", feed.getId(), e.toString());
            return record(feed, -1, "캘린더를 가져오지 못했어요(잠시 후 다시 시도해요)");
        }
        final List<Ics.Occurrence> list = occ;
        Integer n = tx.execute(st -> apply(feed, list, from));
        return record(feed, n == null ? 0 : n, null);
    }

    private int apply(CalendarFeed feed, List<Ics.Occurrence> list, LocalDate from) {
        Map<String, Todo> have = new HashMap<>();
        for (Todo t : todos.findByUserIdAndSourceFeedId(feed.getUserId(), feed.getId())) {
            if (t.getSourceKey() != null) have.putIfAbsent(t.getSourceKey(), t);
        }
        DateTimeFormatter hm = DateTimeFormatter.ofPattern("HH:mm");
        Set<String> seen = new HashSet<>();
        for (Ics.Occurrence o : list) {
            if (!seen.add(o.key())) continue;
            String dateKey = o.date().toString(), time = o.time() == null ? null : hm.format(o.time());
            Todo t = have.remove(o.key());
            if (t == null) {
                t = new Todo(); t.setUserId(feed.getUserId()); t.setSourceFeedId(feed.getId()); t.setSourceKey(o.key());
            } else if (!Objects.equals(t.getDateKey(), dateKey) || !Objects.equals(t.getTimeLabel(), time)) {
                t.setRemindedAt(null); // 일정이 옮겨졌으면 약속 알림 다시
            }
            t.setText(o.title()); t.setDateKey(dateKey); t.setTimeLabel(time); t.setPlace(o.place());
            todos.save(t);
        }
        String fromKey = from.toString();
        for (Todo gone : have.values()) {
            if (!gone.isDone() && gone.getDateKey() != null && gone.getDateKey().compareTo(fromKey) >= 0) todos.delete(gone);
        }
        return seen.size();
    }

    private Result record(CalendarFeed feed, int count, String error) {
        tx.executeWithoutResult(st -> feeds.findById(feed.getId()).ifPresent(f -> {
            f.setLastSyncAt(Instant.now());
            f.setLastError(error == null ? null : (error.length() > 290 ? error.substring(0, 290) : error));
            if (count >= 0) f.setLastCount(count);
            feeds.save(f);
        }));
        return new Result(Math.max(count, 0), error);
    }

    /** 모든 연결 캘린더를 15분마다 */
    @Scheduled(fixedDelayString = "${app.calendar.sync-ms:900000}", initialDelay = 120000)
    public void syncAll() {
        for (CalendarFeed f : feeds.findAll()) {
            try { sync(f); } catch (Exception e) { log.warn("캘린더 {} 동기화 오류", f.getId(), e); }
        }
    }

    /** 캘린더 연결을 지울 때: 가져온 할 일 중 아직 안 한 앞으로의 것만 지움 */
    public void removeImported(CalendarFeed feed) {
        String today = LocalDate.now(zone).toString();
        tx.executeWithoutResult(st -> {
            for (Todo t : todos.findByUserIdAndSourceFeedId(feed.getUserId(), feed.getId())) {
                if (!t.isDone() && t.getDateKey() != null && t.getDateKey().compareTo(today) >= 0) todos.delete(t);
                else { t.setSourceFeedId(null); t.setSourceKey(null); todos.save(t); } // 지난 것·한 것은 보통 할 일로 남김
            }
            feeds.deleteById(feed.getId());
        });
    }

    public ZoneId zone() { return zone; }
}
