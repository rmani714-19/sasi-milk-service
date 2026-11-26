package com.sasimilkservice.vehicle.camera;

import com.sasimilkservice.vehicle.domain.CameraStreamSession;
import com.sasimilkservice.vehicle.domain.Vehicle;
import com.sasimilkservice.vehicle.domain.VehicleCamera;
import com.sasimilkservice.vehicle.repository.VehicleCameraRepository;
import com.sasimilkservice.vehicle.repository.VehicleRepository;
import com.sasimilkservice.vehicle.service.VehicleTrackingService;
import com.sasimilkservice.vehicle.spi.VehicleStatusQuery.VehicleStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Assembles the Live Vehicle Monitoring list: each vehicle with its GPS state, its cameras and who is watching. */
@Service
@Transactional(readOnly = true)
public class LiveMonitoringService {

    public static final Set<String> FILTERS = Set.of("ALL", "ONLINE", "OFFLINE", "STREAMING", "CAMERA_DISCONNECTED");

    private final VehicleRepository vehicles;
    private final VehicleCameraRepository cameras;
    private final VehicleTrackingService tracking;
    private final CameraStreamService streams;

    public LiveMonitoringService(VehicleRepository vehicles, VehicleCameraRepository cameras,
                                 VehicleTrackingService tracking, CameraStreamService streams) {
        this.vehicles = vehicles;
        this.cameras = cameras;
        this.tracking = tracking;
        this.streams = streams;
    }

    public List<VehicleLive> list(String filter) {
        String f = filter == null ? "ALL" : filter.toUpperCase();
        Map<Long, VehicleStatus> gps = tracking.allStatuses().stream()
                .collect(Collectors.toMap(VehicleStatus::vehicleId, s -> s));
        Map<Long, List<VehicleCamera>> camsByVehicle = cameras.findAll().stream()
                .filter(c -> c.getStatus() != VehicleCamera.Status.REMOVED)
                .collect(Collectors.groupingBy(VehicleCamera::getVehicleId));
        Map<Long, Long> watchingByCamera = new HashMap<>();
        Map<Long, Long> watchingByVehicle = new HashMap<>();
        for (CameraStreamSession s : streams.activeSessions()) {
            watchingByCamera.merge(s.getCameraId(), 1L, Long::sum);
            watchingByVehicle.merge(s.getVehicleId(), 1L, Long::sum);
        }

        return vehicles.findAll().stream()
                .filter(v -> v.getStatus() == Vehicle.Status.ACTIVE)
                .map(v -> build(v, gps.get(v.getId()), camsByVehicle.getOrDefault(v.getId(), List.of()),
                        watchingByCamera, watchingByVehicle.getOrDefault(v.getId(), 0L)))
                .filter(v -> matches(v, f))
                .sorted((a, b) -> a.registrationNumber().compareToIgnoreCase(b.registrationNumber()))
                .toList();
    }

    private VehicleLive build(Vehicle v, VehicleStatus gps, List<VehicleCamera> cams, Map<Long, Long> watching, long viewers) {
        List<CameraLive> list = cams.stream().map(c -> new CameraLive(c.getId(), c.getCameraType().name(),
                c.getCameraName(), c.getStatus().name(), c.getConnectivity().name(), c.getLastHeartbeatAt(),
                watching.getOrDefault(c.getId(), 0L).intValue())).toList();
        long online = list.stream().filter(c -> c.connectivity().equals("ONLINE")).count();
        long offline = list.stream().filter(c -> c.connectivity().equals("OFFLINE")).count();
        String cameraStatus = list.isEmpty() ? "NO_CAMERA"
                : offline == 0 && online == list.size() ? "ONLINE"
                : online == 0 && offline == 0 ? "UNKNOWN"
                : online == 0 ? "DISCONNECTED" : offline > 0 ? "PARTIAL" : "ONLINE";
        Instant lastBeat = list.stream().map(CameraLive::lastHeartbeatAt).filter(java.util.Objects::nonNull)
                .max(Instant::compareTo).orElse(null);
        return new VehicleLive(v.getId(), v.getCode(), v.getRegistrationNumber(), v.getDescription(),
                v.getMake(), v.getModel(), v.getDriverId(),
                gps != null && gps.online(), gps == null ? null : gps.lastFixAt(),
                gps == null ? null : gps.latitude(), gps == null ? null : gps.longitude(),
                gps == null ? null : gps.speedKmph(), cameraStatus, (int) viewers, lastBeat, list);
    }

    private static boolean matches(VehicleLive v, String f) {
        return switch (f) {
            case "ONLINE" -> v.gpsOnline() || v.cameras().stream().anyMatch(c -> c.connectivity().equals("ONLINE"));
            case "OFFLINE" -> !v.gpsOnline() && v.cameras().stream().noneMatch(c -> c.connectivity().equals("ONLINE"));
            case "STREAMING" -> v.activeViewers() > 0;
            case "CAMERA_DISCONNECTED" -> v.cameras().stream().anyMatch(c -> c.connectivity().equals("OFFLINE"));
            default -> true;
        };
    }

    public record VehicleLive(long vehicleId, String code, String registrationNumber, String description, String make,
                              String model, Long driverId, boolean gpsOnline, Instant lastFixAt, Double latitude,
                              Double longitude, Double speedKmph, String cameraStatus, int activeViewers,
                              Instant lastCameraHeartbeatAt, List<CameraLive> cameras) {
    }

    public record CameraLive(long id, String cameraType, String cameraName, String status, String connectivity,
                             Instant lastHeartbeatAt, int viewers) {
    }
}
