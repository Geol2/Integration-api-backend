package com.integration.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/** 가져오는 외부 캘린더(구글·애플 iCal 구독 주소). 주소는 암호화해서 저장. */
@Entity
@Table(name = "calendar_feeds")
@Getter
@Setter
@NoArgsConstructor
public class CalendarFeed {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(nullable = false, length = 60)
    private String name;

    /** AES-GCM으로 암호화한 구독 주소(Base64) */
    @Column(name = "url_cipher", nullable = false, length = 2048)
    private String urlCipher;

    /** 화면 표시용: 주소의 호스트(예: calendar.google.com) */
    @Column(length = 120)
    private String host;

    @Column(name = "last_sync_at")
    private Instant lastSyncAt;

    @Column(name = "last_error", length = 300)
    private String lastError;

    @Column(name = "last_count", nullable = false)
    private int lastCount = 0;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();
}
