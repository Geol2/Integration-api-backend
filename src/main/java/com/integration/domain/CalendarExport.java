package com.integration.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * 내 할 일을 캘린더 앱에서 구독하는 주소(사용자당 하나).
 * 주소의 비밀 토큰은 찾기용 해시(tokenHash)와, 설정 화면에 다시 보여 주려고 암호화한 값(tokenCipher)으로 저장.
 */
@Entity
@Table(name = "calendar_exports")
@Getter
@Setter
@NoArgsConstructor
public class CalendarExport {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false, unique = true)
    private Long userId;

    @Column(name = "token_hash", nullable = false, unique = true, length = 64)
    private String tokenHash;

    @Column(name = "token_cipher", nullable = false, length = 200)
    private String tokenCipher;

    @Column(name = "last_fetched_at")
    private Instant lastFetchedAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();
}
