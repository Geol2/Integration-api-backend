package com.integration.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/** 1:N with {@link User}. Mirrors byeolbit_todos in localStorage. */
@Entity
@Table(name = "todos")
@Getter
@Setter
@NoArgsConstructor
public class Todo {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Column(nullable = false)
    private String text;

    @Column(nullable = false)
    private boolean done = false;

    @Column(nullable = false)
    private int sortOrder = 0;

    /** Which day this todo belongs to, e.g. "2026-07-15". Nullable for rows created before per-day todos. */
    @Column(name = "date_key")
    private String dateKey;

    /** Optional time-of-day label, e.g. "14:30". Nullable. */
    @Column(name = "time_label")
    private String timeLabel;

    /** Optional place/location, e.g. "강남역". Nullable. */
    @Column
    private String place;

    /**
     * When the reminder push for this todo was sent. Null = not sent yet, which is what
     * the scheduler scans for, so a todo notifies exactly once. Cleared whenever dateKey
     * or timeLabel changes — a rescheduled appointment gets a fresh reminder.
     */
    @Column(name = "reminded_at")
    private Instant remindedAt;

    /** 외부 캘린더에서 가져온 할 일이면 그 캘린더(CalendarFeed) id. 직접 만든 할 일은 null. */
    @Column(name = "source_feed_id")
    private Long sourceFeedId;

    /** 가져온 일정의 고유값(일정 UID + 반복이면 그 날짜) — 다시 가져올 때 같은 할 일을 찾는 데 씀 */
    @Column(name = "source_key", length = 512)
    private String sourceKey;
}
