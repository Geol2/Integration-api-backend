package com.integration.repository;

import com.integration.domain.User;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {
    Optional<User> findByEmail(String email);
    boolean existsByEmail(String email);

    /** 아직 설문 메일을 안 받았고(surveyEmailSentAt == null), 가입이 기준 시각보다 이전인(=충분히 오래된) 사용자들. */
    List<User> findBySurveyEmailSentAtIsNullAndCreatedAtLessThanEqual(Instant createdBefore);
}
