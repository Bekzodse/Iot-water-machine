package com.watervending.telemetry.repository;

import com.watervending.telemetry.entity.Device;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface DeviceRepository extends JpaRepository<Device, String> {

    List<Device> findAllByOrderByDeviceIdAsc();
}
