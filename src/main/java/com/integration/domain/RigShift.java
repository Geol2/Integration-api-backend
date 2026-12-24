package com.integration.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/**
 * rig(PC에서 도는 AI 작업 도구)의 실행 기록 요약. 실행은 각 PC가 하고 서버는 목록만 보관합니다.
 * 코드·로그·리포트 본문·PC 폴더 경로는 받지 않습니다. 같은 PC의 같은 실행은 한 줄(다시 보내면 덮어씀).
 */
@Entity
@Table(name = "rig_shifts",
        uniqueConstraints = @UniqueConstraint(columnNames = {"user_id", "machine", "shift_id"}),
        indexes = @Index(columnList = "user_id, started_at"))
@Getter
@Setter
@NoArgsConstructor
public class RigShift {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    /** 실행한 PC 이름. */
    @Column(nullable = false, length = 60)
    private String machine;

    /** rig 실행 id, 예: 20261016-172015 (같은 초에 둘이면 -2가 붙음). */
    @Column(name = "shift_id", nullable = false, length = 30)
    private String shiftId;

    /** 설정 이름, 예: rig-self-dev. */
    @Column(nullable = false, length = 100)
    private String rig;

    /** 무엇을 바꿨는지(PR 제목과 같은 말). 없을 수 있음. */
    @Column(length = 200)
    private String title;

    /** 요청 문장의 첫 줄. */
    @Column(nullable = false, length = 500)
    private String task;

    /** ok | stopped | incomplete | error */
    @Column(nullable = false, length = 20)
    private String status;

    /** API 가격으로 계산한 추정 비용(달러). 모르면 null. */
    private Double costUsd;

    /** PR 링크, 한 줄에 하나씩. */
    @Column(nullable = false, length = 2000)
    private String prUrls = "";

    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Column(nullable = false)
    private Instant updatedAt = Instant.now();
}
