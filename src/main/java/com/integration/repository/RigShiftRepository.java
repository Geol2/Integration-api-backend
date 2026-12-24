package com.integration.repository;

import com.integration.domain.RigShift;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface RigShiftRepository extends JpaRepository<RigShift, Long> {
    List<RigShift> findByUserIdOrderByStartedAtDescIdDesc(Long userId, Limit limit);
    Optional<RigShift> findByUserIdAndMachineAndShiftId(Long userId, String machine, String shiftId);
    Optional<RigShift> findByIdAndUserId(Long id, Long userId);
}
