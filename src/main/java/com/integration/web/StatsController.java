package com.integration.web;

import com.integration.security.CurrentUserService;
import com.integration.stats.UsageStatsService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** 앱이 화면을 열 때 "이 화면이 열렸다"만 알려 주는 곳. 숫자만 쌓여요(UsageStatsService). */
@RestController
@RequestMapping("/api/stats")
public class StatsController {

    private final UsageStatsService stats;
    private final CurrentUserService currentUser;

    public StatsController(UsageStatsService stats, CurrentUserService currentUser) {
        this.stats = stats;
        this.currentUser = currentUser;
    }

    public record ScreenHit(String screen) {}

    @PostMapping("/screen")
    public ResponseEntity<Void> screen(@RequestBody ScreenHit hit) {
        Long uid = currentUser.require().getId();
        try {
            stats.recordScreen(uid, hit == null ? null : hit.screen());
        } catch (RuntimeException ignored) {
            // 통계는 덤이라, 드물게 같은 날·화면 첫 줄이 동시에 만들어져 충돌해도 앱에는 오류를 돌려주지 않음
        }
        return ResponseEntity.noContent().build();
    }
}
