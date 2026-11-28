package com.watervending.telemetry.repository;

import com.watervending.telemetry.entity.CommandLog;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface CommandLogRepository extends JpaRepository<CommandLog, String> {

    List<CommandLog> findByDeviceIdOrderByCreatedAtDesc(String deviceId, Pageable pageable);

    List<CommandLog> findAllByOrderByCreatedAtDesc(Pageable pageable);
}
