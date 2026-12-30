package com.integration.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * 기기용 토큰 — PC·파이의 pc-agent, 동기화 스크립트처럼 사람이 로그인하지 않는 프로그램이 쓰는 열쇠.
 * 비밀번호를 파일에 두지 않아도 되고, 비밀번호를 바꿔도 끊기지 않으며, 기기별로 따로 끊을 수 있어요.
 * 토큰 자체(JWT)는 저장하지 않고 고유 id(jti)만 저장합니다 — 끊으면(revoked) 그 jti 의 토큰은 바로 무효.
 */
@Entity
@Table(name = "device_tokens")
@Getter
@Setter
@NoArgsConstructor
public class DeviceToken {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long userId;

    @Column(nullable = false, length = 60)
    private String name;

    @Column(nullable = false, unique = true, length = 40)
    private String jti;

    @Column(nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    private Instant lastUsedAt;

    @Column(nullable = false)
    private boolean revoked = false;

    /** 쓸 수 있는 범위. null = 계정 전체(기존 토큰), "rig" = /api/rig/** 만, "bashtab" = 계정 확인과 로그아웃만. */
    @Column(length = 20)
    private String scope;

    public DeviceToken(Long userId, String name, String jti, String scope) {
        this.userId = userId;
        this.name = name;
        this.jti = jti;
        this.scope = scope;
    }

    /** 이 토큰으로 그 경로를 불러도 되는지. 모르는 범위는 아무 데도 못 쓰게 막습니다. */
    public boolean allows(String path) {
        if (scope == null) return true;
        return switch (scope) {
            case "rig" -> path.startsWith("/api/rig/");
            case "bashtab" -> path.equals("/api/auth/me") || path.equals("/api/devices/current");
            default -> false;
        };
    }
}
