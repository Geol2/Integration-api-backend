package com.integration.repository;

import com.integration.domain.ScreenDaily;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface ScreenDailyRepository extends JpaRepository<ScreenDaily, Long> {
    Optional<ScreenDaily> findByDateKeyAndScreen(String dateKey, String screen);

    List<ScreenDaily> findByDateKeyGreaterThanEqualOrderByDateKeyAsc(String since);

    @Modifying
    @Query("delete from ScreenDaily s where s.dateKey < :before")
    int deleteOlderThan(@Param("before") String before);
}
