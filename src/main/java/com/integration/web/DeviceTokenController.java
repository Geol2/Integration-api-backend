package com.integration.web;

import com.integration.domain.DeviceToken;
import com.integration.domain.User;
import com.integration.repository.DeviceTokenRepository;
import com.integration.security.CurrentUserService;
import com.integration.security.DeviceTokenService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;

/**
 * 기기용 토큰 발급·목록·끊기. 웹에서 만들면 토큰을 한 번만 보여 주고, PC·파이의 ~/.momentum.env 에
 * MOMENTUM_TOKEN=... 으로 넣으면 pc-agent·동기화가 비밀번호 없이 동작합니다.
 *
 *  - POST   /api/devices       { name, scope? }  → { id, name, scope, token }  (token 은 이때만).
 *                             scope 를 "rig" 로 하면 /api/rig/** 에만 쓸 수 있는 토큰, 없으면 계정 전체
 *  - GET    /api/devices                 → [{ id, name, scope, createdAt, lastUsedAt }]
 *  - DELETE /api/devices/{id}            → 끊기(그 토큰은 즉시 무효)
 *  - DELETE /api/devices/current         → 이 요청에 쓴 기기 토큰 자신을 끊기(bashtab 로그아웃)
 */
@RestController
@RequestMapping("/api/devices")
public class DeviceTokenController {

    public record CreateRequest(String name, String scope) {}
    public record Created(Long id, String name, String scope, String token) {}
    public record View(Long id, String name, String scope, Instant createdAt, Instant lastUsedAt) {
        static View of(DeviceToken d) { return new View(d.getId(), d.getName(), d.getScope(), d.getCreatedAt(), d.getLastUsedAt()); }
    }

    private final DeviceTokenRepository devices;
    private final CurrentUserService currentUser;
    private final DeviceTokenService tokens;

    public DeviceTokenController(DeviceTokenRepository devices, CurrentUserService currentUser, DeviceTokenService tokens) {
        this.devices = devices;
        this.currentUser = currentUser;
        this.tokens = tokens;
    }

    @PostMapping
    public Created create(@RequestBody CreateRequest req) {
        User u = currentUser.require();
        String name = req.name() == null ? "" : req.name().strip();
        if (name.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "기기 이름을 정해 주세요.");
        String scope = req.scope() == null || req.scope().isBlank() ? null : req.scope().strip();
        if (scope != null && !scope.equals("rig")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "모르는 토큰 범위예요.");
        DeviceTokenService.Issued i = tokens.issue(u, name, scope);
        DeviceToken d = i.device();
        return new Created(d.getId(), d.getName(), d.getScope(), i.token());
    }

    @GetMapping
    public List<View> list() {
        return devices.findByUserIdAndRevokedFalseOrderByCreatedAtDesc(currentUser.require().getId()).stream().map(View::of).toList();
    }

    @DeleteMapping("/current")
    public ResponseEntity<Void> revokeCurrent(@RequestHeader("Authorization") String authorization) {
        tokens.revokeSelf(authorization.substring("Bearer ".length())); // 필터를 통과했으므로 Bearer 토큰
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> revoke(@PathVariable Long id) {
        DeviceToken d = devices.findByIdAndUserId(id, currentUser.require().getId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "그 기기를 찾을 수 없어요."));
        d.setRevoked(true);
        devices.save(d);
        return ResponseEntity.noContent().build();
    }
}
