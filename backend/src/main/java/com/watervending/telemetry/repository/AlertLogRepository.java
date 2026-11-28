package com.watervending.telemetry.repository;

import com.watervending.telemetry.entity.AlertLog;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AlertLogRepository extends JpaRepository<AlertLog, Long> {

    List<AlertLog> findAllByOrderByCreatedAtDesc(Pageable pageable);

    List<AlertLog> findByDeviceIdAndTypeAndResolvedFalse(String deviceId, String type);
}
