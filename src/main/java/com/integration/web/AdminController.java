package com.integration.web;

import com.integration.domain.User;
import com.integration.repository.UserRepository;
import com.integration.security.CurrentUserService;
import com.integration.stats.UsageStatsService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;

/**
 * 소유자(관리자) 전용 조회. 역할(Role) 시스템이 따로 없어, 로그인한 사용자의 이메일이
 * 설정된 관리자 이메일(app.admin.email)과 같을 때만 허용한다. 그 외는 403.
 * (경로는 /api/** 라 SecurityConfig 상 이미 로그인 필요 — 여기서 관리자인지 한 번 더 확인)
 */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

    private final UserRepository users;
    private final CurrentUserService currentUser;
    private final UsageStatsService stats;
    private final String adminEmail;

    public AdminController(UserRepository users,
                           CurrentUserService currentUser,
                           UsageStatsService stats,
                           @Value("${app.admin.email:}") String adminEmail) {
        this.users = users;
        this.currentUser = currentUser;
        this.stats = stats;
        this.adminEmail = adminEmail;
    }

    /**
     * 운영 통계: 기능별로 최근 7·30일에 쓴 사람 수, 화면별 방문 수·방문자 수(최근 days일).
     * 숫자만 — 누가 무엇을 했는지는 담기지 않는다.
     */
    @GetMapping("/stats")
    public UsageStatsService.Report stats(@RequestParam(defaultValue = "30") int days) {
        requireAdmin();
        return stats.report(days);
    }

    /** 사용자 1명의 요약 행. 비밀번호 해시 등 민감값은 내보내지 않는다. */
    public record UserRow(Long id, String email, String name, Instant createdAt, Instant lastLoginAt) {
        static UserRow of(User u) {
            return new UserRow(u.getId(), u.getEmail(), u.getName(), u.getCreatedAt(), u.getLastLoginAt());
        }
    }

    /**
     * 최근 로그인순 사용자 목록(최근이 위, 한 번도 로그인 안 한 사용자는 맨 아래).
     * 관리자만 접근 가능.
     */
    @GetMapping("/users")
    public List<UserRow> users() {
        requireAdmin();
        return users.findAll().stream()
                // lastLoginAt 내림차순(최근 먼저), null(미로그인)은 맨 뒤로.
                .sorted(Comparator.comparing(User::getLastLoginAt,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .map(UserRow::of)
                .toList();
    }

    private void requireAdmin() {
        User me = currentUser.require();
        // 관리자 이메일이 비어 있으면(미설정) 아무도 통과 못 함 — fail-closed.
        if (adminEmail.isBlank() || !adminEmail.equalsIgnoreCase(me.getEmail())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "관리자만 접근할 수 있어요.");
        }
    }
}
