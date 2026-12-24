package com.integration.web;

import com.integration.domain.DeviceToken;
import com.integration.domain.User;
import com.integration.repository.DeviceTokenRepository;
import com.integration.repository.UserRepository;
import com.integration.security.CurrentUserService;
import com.integration.security.CustomUserDetailsService;
import com.integration.security.JwtAuthenticationFilter;
import com.integration.security.JwtService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** rig 실행 기록 저장·조회와, rig 전용 기기 토큰이 다른 API에 못 쓰이는지(H2 메모리 DB, 진짜 JWT 필터). */
@DataJpaTest
@Import({RigShiftController.class, CurrentUserService.class, CustomUserDetailsService.class})
class RigShiftControllerTest {

    private static final Instant T0 = Instant.parse("2026-10-16T08:20:15Z");

    @Autowired RigShiftController shifts;
    @Autowired CustomUserDetailsService details;
    @Autowired UserRepository users;
    @Autowired DeviceTokenRepository devices;

    private final JwtService jwt = new JwtService("test-secret-test-secret-test-secret-32bytes!", 60);
    private User me;
    private User other;

    @BeforeEach
    void setUp() {
        me = user("me@example.com");
        other = user("other@example.com");
    }

    @AfterEach
    void logout() {
        SecurityContextHolder.clearContext();
    }

    private User user(String email) {
        return users.save(new User(email, "x", "이름"));
    }

    private String token(User u, String jti, String scope) {
        devices.save(new DeviceToken(u.getId(), "pc", jti, scope));
        return jwt.issueTyped(u.getEmail(), "device", Duration.ofDays(1), Map.of("jti", jti));
    }

    /** 그 토큰으로 경로를 부른 것처럼 필터를 돌리고, 로그인됐는지 알려 줌. */
    private boolean authenticates(String token, String path) throws Exception {
        SecurityContextHolder.clearContext();
        var req = new MockHttpServletRequest("GET", path);
        req.addHeader("Authorization", "Bearer " + token);
        new JwtAuthenticationFilter(jwt, details).doFilter(req, new MockHttpServletResponse(), new MockFilterChain());
        return SecurityContextHolder.getContext().getAuthentication() != null;
    }

    private static RigShiftController.ShiftRequest shift(String machine, String id, String status, Instant at, List<String> prs) {
        return new RigShiftController.ShiftRequest(machine, id, "rig-self-dev", "serve: 제목", "요청", status, 1.25, prs, at);
    }

    @Test
    void savesListsNewestFirstAndOverwritesTheSameRun() throws Exception {
        authenticates(token(me, "j1", "rig"), "/api/rig/shifts");
        shifts.save(shift("win", "20261016-172015", "incomplete", T0, null));
        shifts.save(shift("mac", "20261016-180000", "ok", T0.plusSeconds(60), List.of()));
        // 같은 PC·실행을 다시 보내면 한 줄 그대로, 내용만 새로
        shifts.save(shift("win", "20261016-172015", "ok", T0, List.of("https://github.com/Geol2/rig/pull/94")));

        var list = shifts.list(100);
        assertThat(list).extracting(RigShiftController.ShiftView::machine).containsExactly("mac", "win");
        assertThat(list.get(1).status()).isEqualTo("ok");
        assertThat(list.get(1).prUrls()).containsExactly("https://github.com/Geol2/rig/pull/94");
        assertThat(shifts.list(1)).hasSize(1);
    }

    @Test
    void otherUsersRunsAreNeitherSeenNorDeleted() throws Exception {
        String mine = token(me, "j1", "rig");
        String theirs = token(other, "j2", "rig");
        authenticates(mine, "/api/rig/shifts");
        Long id = shifts.save(shift("win", "20261016-172015", "ok", T0, null)).id();

        authenticates(theirs, "/api/rig/shifts");
        assertThat(shifts.list(100)).isEmpty();
        assertThatThrownBy(() -> shifts.delete(id)).isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");

        authenticates(mine, "/api/rig/shifts");
        shifts.delete(id);
        assertThat(shifts.list(100)).isEmpty();
    }

    @Test
    void rejectsBadInput() throws Exception {
        authenticates(token(me, "j1", "rig"), "/api/rig/shifts");
        for (var bad : List.of(
                shift(" ", "20261016-172015", "ok", T0, null),
                shift("win", "../etc", "ok", T0, null),
                shift("win", "20261016-172015", "great", T0, null),
                shift("win", "20261016-172015", "ok", null, null),
                shift("win", "20261016-172015", "ok", T0, List.of("javascript:alert(1)")),
                shift("win", "20261016-172015", "ok", T0, List.of("https://github.com/a/b/pull/1\nhttps://evil.test")))) {
            assertThatThrownBy(() -> shifts.save(bad)).isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
        }
        assertThat(shifts.list(100)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/diary", "/api/devices", "/api/ai/key", "/mcp", "/api/rig", "/api/rigged"})
    void rigTokenWorksOnlyOnRigPaths(String path) throws Exception {
        String rig = token(me, "j-rig", "rig");
        String full = token(me, "j-full", null); // 이미 쓰고 있는 토큰: 범위 없음 = 지금처럼 전체
        String unknown = token(me, "j-unknown", "later");
        assertThat(authenticates(rig, path)).isFalse();
        assertThat(authenticates(rig, "/api/rig/shifts")).isTrue();
        assertThat(authenticates(full, path)).isTrue();
        assertThat(authenticates(unknown, path)).isFalse();
        assertThat(authenticates(unknown, "/api/rig/shifts")).isFalse();
    }
}
