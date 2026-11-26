package com.sasimilkservice.vehicle.api;

import com.sasimilkservice.vehicle.camera.CameraStreamService;
import com.sasimilkservice.vehicle.camera.CameraStreamService.Heartbeat;
import com.sasimilkservice.vehicle.camera.CameraStreamService.StartResult;
import com.sasimilkservice.vehicle.camera.CameraUsageService;
import com.sasimilkservice.vehicle.camera.CameraUsageService.UsageRow;
import com.sasimilkservice.vehicle.camera.LiveMonitoringService;
import com.sasimilkservice.vehicle.camera.LiveMonitoringService.VehicleLive;
import com.sasimilkservice.vehicle.domain.CameraStreamSession;
import com.sasimilkservice.vehicle.domain.CameraStreamSession.Quality;
import com.sasimilkservice.vehicle.domain.VehicleAlert;
import com.sasimilkservice.vehicle.api.dto.VehicleDtos.AlertResponse;
import com.sasimilkservice.vehicle.service.VehicleAlertService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Live Vehicle Monitoring: the vehicle list, on-demand viewing sessions, data usage and camera alerts.
 * Nothing streams until a user starts a session; the session token is short-lived and checked by the media server.
 */
@RestController
@RequestMapping("/api/v1")
public class CameraStreamController {

    private static final String VIEW = "hasAnyAuthority('VIEW_CAMERA','ALL')";
    private static final String ADMIN = "hasAnyAuthority('MANAGE_VEHICLES','ALL')";
    private static final Set<VehicleAlert.AlertType> CAMERA_ALERTS = Set.of(
            VehicleAlert.AlertType.CAMERA_OFFLINE, VehicleAlert.AlertType.CAMERA_RECONNECTED,
            VehicleAlert.AlertType.STORAGE_ERROR, VehicleAlert.AlertType.VIDEO_SIGNAL_LOST,
            VehicleAlert.AlertType.POWER_LOST, VehicleAlert.AlertType.STORAGE_TAMPER);

    private final CameraStreamService streams;
    private final LiveMonitoringService monitoring;
    private final CameraUsageService usage;
    private final VehicleAlertService alerts;

    public CameraStreamController(CameraStreamService streams, LiveMonitoringService monitoring,
                                  CameraUsageService usage, VehicleAlertService alerts) {
        this.streams = streams;
        this.monitoring = monitoring;
        this.usage = usage;
        this.alerts = alerts;
    }

    @GetMapping("/live-monitoring/vehicles")
    @PreAuthorize(VIEW)
    public List<VehicleLive> vehicles(@RequestParam(defaultValue = "ALL") String filter) {
        return monitoring.list(filter);
    }

    @PostMapping("/cameras/{cameraId}/stream/start")
    @PreAuthorize(VIEW)
    public StartResult start(@PathVariable long cameraId, @RequestBody(required = false) StartRequest r,
                             HttpServletRequest http) {
        return streams.start(cameraId, r == null || r.quality() == null ? Quality.LOW : r.quality(), clientIp(http));
    }

    @PostMapping("/streams/{sessionId}/heartbeat")
    @PreAuthorize(VIEW)
    public Heartbeat heartbeat(@PathVariable UUID sessionId, @RequestBody(required = false) HeartbeatRequest r) {
        return streams.heartbeat(sessionId, r == null ? null : r.packetLossPct(), r == null ? null : r.rttMs());
    }

    @PostMapping("/streams/{sessionId}/quality")
    @PreAuthorize(VIEW)
    public StartResult quality(@PathVariable UUID sessionId, @RequestBody StartRequest r) {
        return streams.changeQuality(sessionId, r.quality() == null ? Quality.LOW : r.quality());
    }

    @PostMapping("/streams/{sessionId}/stop")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize(VIEW)
    public void stop(@PathVariable UUID sessionId) {
        streams.stop(sessionId);
    }

    @GetMapping("/vehicles/{vehicleId}/camera-usage")
    @PreAuthorize(VIEW)
    public List<UsageRow> vehicleUsage(@PathVariable long vehicleId,
                                       @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                       @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                       @RequestParam(defaultValue = "daily") String period) {
        return usage.usage(vehicleId, from(from), to(to), period.equalsIgnoreCase("monthly"));
    }

    @GetMapping("/camera-usage")
    @PreAuthorize(VIEW)
    public List<UsageRow> allUsage(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                   @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                   @RequestParam(defaultValue = "daily") String period) {
        return usage.usage(null, from(from), to(to), period.equalsIgnoreCase("monthly"));
    }

    /** Who watched which camera, when and for how long — newest first. */
    @GetMapping("/camera-sessions")
    @PreAuthorize(ADMIN)
    public List<SessionResponse> sessions(@RequestParam(required = false) Long vehicleId) {
        return streams.recentSessions(vehicleId).stream().map(SessionResponse::from).toList();
    }

    @GetMapping("/camera-alerts")
    @PreAuthorize(VIEW)
    public List<AlertResponse> cameraAlerts() {
        return alerts.list(null, null).stream().filter(a -> CAMERA_ALERTS.contains(a.getAlertType()))
                .map(AlertResponse::from).toList();
    }

    private static LocalDate from(LocalDate d) {
        return d == null ? LocalDate.now().minusDays(30) : d;
    }

    private static LocalDate to(LocalDate d) {
        return d == null ? LocalDate.now() : d;
    }

    private static String clientIp(HttpServletRequest r) {
        String fwd = r.getHeader("X-Forwarded-For");
        return fwd != null && !fwd.isBlank() ? fwd.split(",")[0].trim() : r.getRemoteAddr();
    }

    public record StartRequest(Quality quality) {
    }

    public record HeartbeatRequest(BigDecimal packetLossPct, Integer rttMs) {
    }

    public record SessionResponse(UUID id, long cameraId, long vehicleId, long userId, String username, String quality,
                                  String protocol, String status, Instant startedAt, Instant endedAt, String endReason,
                                  String clientIp, long estimatedBytes, int qualityChanges) {
        static SessionResponse from(CameraStreamSession s) {
            return new SessionResponse(s.getPublicId(), s.getCameraId(), s.getVehicleId(), s.getUserId(),
                    s.getUsername(), s.getQuality().name(), s.getProtocol(), s.getStatus().name(), s.getStartedAt(),
                    s.getEndedAt(), s.getEndReason() == null ? null : s.getEndReason().name(), s.getClientIp(),
                    s.getEstimatedBytes(), s.getQualityChanges());
        }
    }
}
