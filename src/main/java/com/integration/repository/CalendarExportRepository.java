package com.integration.repository;

import com.integration.domain.CalendarExport;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface CalendarExportRepository extends JpaRepository<CalendarExport, Long> {
    Optional<CalendarExport> findByUserId(Long userId);
    Optional<CalendarExport> findByTokenHash(String tokenHash);
}
