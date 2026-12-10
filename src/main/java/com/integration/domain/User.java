package com.integration.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

@Entity
@Table(name = "users")
@Getter
@Setter
@NoArgsConstructor
public class User {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true)
    private String email;

    @Column(nullable = false)
    private String passwordHash;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false, updatable = false)
    private Instant createdAt = Instant.now();

    /** 비밀번호를 마지막으로 바꾼 시각. 이보다 먼저 발급된 토큰은 모두 무효(다른 기기 로그아웃). */
    private Instant passwordChangedAt;

    /** 마지막으로 로그인한 시각. 명시 로그인뿐 아니라 저장된 토큰으로 앱을 연(자동 로그인) 경우도 포함. 기존 행은 null. */
    private Instant lastLoginAt;

    /** 만족도 설문 메일을 보낸 시각. 가입 후 일정 기간이 지난 사용자에게 딱 1회만 보내며, 채워져 있으면 다시 보내지 않음. */
    private Instant surveyEmailSentAt;

    public User(String email, String passwordHash, String name) {
        this.email = email;
        this.passwordHash = passwordHash;
        this.name = name;
    }

    public Instant getPasswordChangedAt() { return passwordChangedAt; }
    public void setPasswordChangedAt(Instant passwordChangedAt) { this.passwordChangedAt = passwordChangedAt; }
}
