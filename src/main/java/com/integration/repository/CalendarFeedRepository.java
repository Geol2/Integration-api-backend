package com.integration.repository;

import com.integration.domain.CalendarFeed;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface CalendarFeedRepository extends JpaRepository<CalendarFeed, Long> {
    List<CalendarFeed> findByUserIdOrderByIdAsc(Long userId);
    Optional<CalendarFeed> findByIdAndUserId(Long id, Long userId);
    long countByUserId(Long userId);
}
