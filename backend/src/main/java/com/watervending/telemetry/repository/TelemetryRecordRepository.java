package com.watervending.telemetry.repository;

import com.watervending.telemetry.entity.TelemetryRecord;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface TelemetryRecordRepository extends JpaRepository<TelemetryRecord, Long> {

    List<TelemetryRecord> findByDeviceIdOrderByTimestampDesc(String deviceId, Pageable pageable);

    long countByDeviceIdAndBufferedTrue(String deviceId);
}
