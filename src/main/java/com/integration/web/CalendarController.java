package com.integration.web;

import com.integration.calendar.CalendarCrypto;
import com.integration.calendar.CalendarSyncService;
import com.integration.calendar.Ics;
import com.integration.calendar.SafeFetch;
import com.integration.domain.CalendarExport;
import com.integration.domain.CalendarFeed;
import com.integration.domain.Todo;
import com.integration.repository.CalendarExportRepository;
import com.integration.repository.CalendarFeedRepository;
import com.integration.repository.TodoRepository;
import com.integration.security.CurrentUserService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/**
 * 캘린더 연결.
 * <ul>
 *   <li>가져오기: 구글·애플 캘린더의 iCal 구독 주소를 등록하면 그 일정을 할 일로(15분마다 다시)</li>
 *   <li>내보내기: 내 할 일을 캘린더 앱이 구독할 수 있는 비밀 주소(/api/calendar/ics/{토큰}.ics)</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/calendar")
public class CalendarController {
    private static final int MAX_FEEDS = 5;

    private final CalendarFeedRepository feeds;
    private final CalendarExportRepository exports;
    private final TodoRepository todos;
    private final CalendarSyncService sync;
    private final CalendarCrypto crypto;
    private final CurrentUserService currentUser;

    public CalendarController(CalendarFeedRepository feeds, CalendarExportRepository exports, TodoRepository todos,
                              CalendarSyncService sync, CalendarCrypto crypto, CurrentUserService currentUser) {
        this.feeds = feeds; this.exports = exports; this.todos = todos; this.sync = sync; this.crypto = crypto; this.currentUser = currentUser;
    }

    public record FeedDto(Long id, String name, String host, Instant lastSyncAt, String lastError, int lastCount) {
        static FeedDto of(CalendarFeed f) { return new FeedDto(f.getId(), f.getName(), f.getHost(), f.getLastSyncAt(), f.getLastError(), f.getLastCount()); }
    }
    public record ExportDto(String path, Instant lastFetchedAt) {}
    public record Overview(List<FeedDto> feeds, ExportDto export) {}
    public record AddFeed(String name, String url) {}

    private ExportDto exportDto(CalendarExport e) {
        return new ExportDto("/api/calendar/ics/" + crypto.decrypt(e.getTokenCipher()) + ".ics", e.getLastFetchedAt());
    }

    @GetMapping
    public Overview overview() {
        Long uid = currentUser.requireId();
        return new Overview(feeds.findByUserIdOrderByIdAsc(uid).stream().map(FeedDto::of).toList(),
                exports.findByUserId(uid).map(this::exportDto).orElse(null));
    }

    @PostMapping("/feeds")
    public FeedDto add(@RequestBody AddFeed req) {
        Long uid = currentUser.requireId();
        if (feeds.countByUserId(uid) >= MAX_FEEDS) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "캘린더는 " + MAX_FEEDS + "개까지 연결할 수 있어요");
        URI u;
        try { u = SafeFetch.check(req == null ? null : req.url()); }
        catch (SafeFetch.Blocked e) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage()); }
        CalendarFeed f = new CalendarFeed();
        f.setUserId(uid);
        String host = u.getHost().toLowerCase();
        String name = req.name() == null || req.name().isBlank()
                ? (host.contains("google") ? "구글 캘린더" : host.contains("icloud") ? "애플 캘린더" : "캘린더")
                : req.name().trim();
        f.setName(name.length() > 60 ? name.substring(0, 60) : name);
        f.setHost(host.length() > 120 ? host.substring(0, 120) : host);
        f.setUrlCipher(crypto.encrypt(u.toString()));
        f = feeds.save(f);
        sync.sync(f); // 바로 한 번 가져와서 되는지 보여 줌
        return FeedDto.of(feeds.findById(f.getId()).orElse(f));
    }

    @PostMapping("/feeds/{id}/sync")
    public FeedDto syncNow(@PathVariable Long id) {
        CalendarFeed f = feeds.findByIdAndUserId(id, currentUser.requireId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        sync.sync(f);
        return FeedDto.of(feeds.findById(id).orElse(f));
    }

    @DeleteMapping("/feeds/{id}")
    public void remove(@PathVariable Long id) {
        CalendarFeed f = feeds.findByIdAndUserId(id, currentUser.requireId()).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        sync.removeImported(f);
    }

    /** 내보내기 주소 만들기(이미 있으면 새 주소로 바꿈 — 예전 주소는 바로 막힘) */
    @PostMapping("/export")
    public ExportDto createExport() {
        Long uid = currentUser.requireId();
        CalendarExport e = exports.findByUserId(uid).orElseGet(CalendarExport::new);
        String token = CalendarCrypto.newToken();
        e.setUserId(uid);
        e.setTokenHash(CalendarCrypto.sha256(token));
        e.setTokenCipher(crypto.encrypt(token));
        e.setLastFetchedAt(null);
        return exportDto(exports.save(e));
    }

    @DeleteMapping("/export")
    public void deleteExport() {
        exports.findByUserId(currentUser.requireId()).ifPresent(exports::delete);
    }

    /** 캘린더 앱이 구독하는 주소(로그인 없이, 비밀 토큰으로) — SecurityConfig에서 열어 둠 */
    @GetMapping("/ics/{file}")
    public ResponseEntity<String> ics(@PathVariable String file) {
        String token = file.endsWith(".ics") ? file.substring(0, file.length() - 4) : file;
        if (token.length() < 20 || token.length() > 64) return ResponseEntity.notFound().build();
        CalendarExport e = exports.findByTokenHash(CalendarCrypto.sha256(token)).orElse(null);
        if (e == null) return ResponseEntity.notFound().build();
        if (e.getLastFetchedAt() == null || e.getLastFetchedAt().isBefore(Instant.now().minus(10, ChronoUnit.MINUTES))) {
            e.setLastFetchedAt(Instant.now()); exports.save(e);
        }
        String since = LocalDate.now(sync.zone()).minusDays(30).toString();
        List<Ics.OutEvent> out = new ArrayList<>();
        // 캘린더에서 가져온 할 일은 빼고(구독한 캘린더에 같은 일정이 두 번 보이지 않게) 직접 만든 것만
        for (Todo t : todos.findByUserIdAndSourceFeedIdIsNullAndDateKeyGreaterThanEqual(e.getUserId(), since)) {
            if (out.size() >= 1500) break;
            LocalDate d;
            try { d = LocalDate.parse(t.getDateKey()); } catch (Exception x) { continue; }
            LocalTime time = null;
            if (t.getTimeLabel() != null && t.getTimeLabel().matches("\\d{1,2}:\\d{2}")) {
                String[] hm = t.getTimeLabel().split(":");
                int h = Integer.parseInt(hm[0]), m = Integer.parseInt(hm[1]);
                if (h < 24 && m < 60) time = LocalTime.of(h, m);
            }
            out.add(new Ics.OutEvent("todo-" + t.getId() + "@momentum.geol2.com", t.getText(), d, time, t.getPlace(), t.isDone()));
        }
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("text/calendar; charset=utf-8"))
                .header("Cache-Control", "private, max-age=300")
                .header("X-Robots-Tag", "noindex")
                .body(Ics.write("달빛 서랍 할 일", out, sync.zone()));
    }
}
