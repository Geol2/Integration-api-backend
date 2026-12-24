package com.integration.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * 화면 방문 통계 — 날짜·화면별 숫자만 남깁니다(누가 봤는지는 저장하지 않음).
 *
 * <p>views = 그날 그 화면이 열린 횟수, visitors = 그날 그 화면을 연 사람 수.
 * 사람 수를 세려고 서버 메모리에서만 하루짜리 무작위 값으로 가린 식별값을 잠깐 들고 있고,
 * DB에는 사용자 id가 남지 않습니다({@link com.integration.stats.UsageStatsService}).
 */
@Entity
@Table(name = "screen_daily", uniqueConstraints = @UniqueConstraint(columnNames = {"date_key", "screen"}))
@Getter
@Setter
@NoArgsConstructor
public class ScreenDaily {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** 서버 시간대(app.push.zone, 기본 Asia/Seoul) 기준 "2026-12-24" */
    @Column(name = "date_key", nullable = false, length = 10)
    private String dateKey;

    @Column(nullable = false, length = 32)
    private String screen;

    @Column(nullable = false)
    private long views = 0;

    @Column(nullable = false)
    private long visitors = 0;
}
