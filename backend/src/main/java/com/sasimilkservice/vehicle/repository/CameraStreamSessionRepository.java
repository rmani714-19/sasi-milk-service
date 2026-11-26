package com.sasimilkservice.vehicle.repository;

import com.sasimilkservice.vehicle.domain.CameraStreamSession;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CameraStreamSessionRepository extends JpaRepository<CameraStreamSession, Long> {

    Optional<CameraStreamSession> findByPublicId(UUID publicId);

    Optional<CameraStreamSession> findByUserIdAndCameraIdAndStatus(Long userId, Long cameraId, CameraStreamSession.Status status);

    List<CameraStreamSession> findByStatus(CameraStreamSession.Status status);

    long countByUserIdAndStatus(Long userId, CameraStreamSession.Status status);

    long countByCameraIdAndStatus(Long cameraId, CameraStreamSession.Status status);

    List<CameraStreamSession> findByCameraIdAndStatus(Long cameraId, CameraStreamSession.Status status);

    List<CameraStreamSession> findByVehicleIdOrderByStartedAtDesc(Long vehicleId);

    List<CameraStreamSession> findTop200ByOrderByStartedAtDesc();

    java.util.Optional<CameraStreamSession> findByTokenHashAndStatus(String tokenHash, CameraStreamSession.Status status);
}
