package com.sasimilkservice.vehicle.camera;

import com.sasimilkservice.audit.spi.AuditRecorder;
import com.sasimilkservice.common.error.BusinessRuleException;
import com.sasimilkservice.common.error.NotFoundException;
import com.sasimilkservice.vehicle.domain.CameraStreamSession.EndReason;
import com.sasimilkservice.vehicle.domain.VehicleAlert;
import com.sasimilkservice.vehicle.domain.VehicleCamera;
import com.sasimilkservice.vehicle.domain.VehicleCamera.Connectivity;
import com.sasimilkservice.vehicle.provider.VehicleCameraProvider;
import com.sasimilkservice.vehicle.provider.VehicleCameraProvider.CameraStatus;
import com.sasimilkservice.vehicle.repository.VehicleCameraRepository;
import com.sasimilkservice.vehicle.service.VehicleAlertService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/**
 * Watches camera connectivity. Every minute each active camera is checked with the provider; a change to
 * OFFLINE raises "Camera disconnected" (and ends any live views), a change back raises "Camera reconnected".
 * Hardware events the provider reports (storage error, video signal lost, power lost, storage tampering) come in
 * through {@link #reportEvent} — they are only ever raised from reliable device events, never guessed.
 */
@Service
@Transactional(readOnly = true)
public class CameraHealthService {

    private final VehicleCameraRepository cameras;
    private final VehicleCameraProvider provider;
    private final VehicleAlertService alerts;
    private final CameraAlertNotifier notifier;
    private final CameraStreamService streams;
    private final CameraStreamingProperties props;
    private final JdbcTemplate jdbc;
    private final AuditRecorder audit;

    public CameraHealthService(VehicleCameraRepository cameras, VehicleCameraProvider provider,
                               VehicleAlertService alerts, CameraAlertNotifier notifier, CameraStreamService streams,
                               CameraStreamingProperties props, JdbcTemplate jdbc, AuditRecorder audit) {
        this.cameras = cameras;
        this.provider = provider;
        this.alerts = alerts;
        this.notifier = notifier;
        this.streams = streams;
        this.props = props;
        this.jdbc = jdbc;
        this.audit = audit;
    }

    /** Poll every active camera. Does nothing while only the MOCK provider is connected — it would call every camera offline. */
    @Scheduled(fixedDelayString = "${sasi.vehicle.camera.health-check-interval:PT1M}", initialDelayString = "PT30S")
    @Transactional
    public void checkAll() {
        if (!props.healthCheckEnabled() || "MOCK".equals(provider.name())) {
            return;
        }
        for (VehicleCamera c : cameras.findAll()) {
            if (c.getStatus() == VehicleCamera.Status.ACTIVE) {
                apply(c, provider.getCameraStatus(providerId(c)));
            }
        }
    }

    /** "Test connection": ask the provider now and report plainly what it says. */
    @Transactional
    public TestResult test(long vehicleId, long cameraId) {
        VehicleCamera c = requireOnVehicle(vehicleId, cameraId);
        if ("MOCK".equals(provider.name())) {
            return new TestResult(false, provider.name(), Instant.now(),
                    "No camera streaming service is connected yet, so the connection cannot be tested.");
        }
        CameraStatus st = provider.getCameraStatus(providerId(c));
        apply(c, st);
        return new TestResult(st.online(), provider.name(), Instant.now(),
                st.online() ? "The camera is reachable." : "The camera did not respond.");
    }

    @Transactional
    void apply(VehicleCamera c, CameraStatus st) {
        Connectivity now = st.online() ? Connectivity.ONLINE : Connectivity.OFFLINE;
        if (st.online()) {
            c.setLastHeartbeatAt(st.lastSeenAt() != null ? st.lastSeenAt() : Instant.now());
        }
        Connectivity before = c.getConnectivity();
        if (before == now) {
            return;
        }
        c.setConnectivity(now);
        c.setLastStatusChangeAt(Instant.now());
        jdbc.update("insert into camera_health_log (camera_id, vehicle_id, connectivity, detail) values (?, ?, ?, ?)",
                c.getId(), c.getVehicleId(), now.name(), "was " + before);
        String label = label(c);
        if (now == Connectivity.OFFLINE && before == Connectivity.ONLINE) {
            streams.endAllFor(c.getId(), EndReason.OFFLINE);
            raise(c, VehicleAlert.AlertType.CAMERA_OFFLINE, VehicleAlert.Severity.WARNING, label + " lost its connection");
        } else if (now == Connectivity.ONLINE && before == Connectivity.OFFLINE) {
            alerts.autoClear(c.getVehicleId(), VehicleAlert.AlertType.CAMERA_OFFLINE);
            raise(c, VehicleAlert.AlertType.CAMERA_RECONNECTED, VehicleAlert.Severity.INFO, label + " is back online");
        }
    }

    /** A hardware event from the camera / DVR. {@code active=false} means the condition has cleared. */
    @Transactional
    public void reportEvent(long vehicleId, long cameraId, VehicleAlert.AlertType type, boolean active, String detail) {
        VehicleCamera c = requireOnVehicle(vehicleId, cameraId);
        if (!EVENT_TYPES.contains(type)) {
            throw new BusinessRuleException("Not a camera event: " + type);
        }
        if (!active) {
            alerts.autoClear(vehicleId, type);
            return;
        }
        VehicleAlert.Severity sev = (type == VehicleAlert.AlertType.POWER_LOST || type == VehicleAlert.AlertType.STORAGE_TAMPER)
                ? VehicleAlert.Severity.CRITICAL : VehicleAlert.Severity.WARNING;
        raise(c, type, sev, label(c) + ": " + describe(type) + (detail == null || detail.isBlank() ? "" : " (" + detail + ")"));
    }

    private static final List<VehicleAlert.AlertType> EVENT_TYPES = List.of(
            VehicleAlert.AlertType.STORAGE_ERROR, VehicleAlert.AlertType.VIDEO_SIGNAL_LOST,
            VehicleAlert.AlertType.POWER_LOST, VehicleAlert.AlertType.STORAGE_TAMPER,
            VehicleAlert.AlertType.CAMERA_OFFLINE, VehicleAlert.AlertType.CAMERA_RECONNECTED);

    private void raise(VehicleCamera c, VehicleAlert.AlertType type, VehicleAlert.Severity sev, String message) {
        alerts.raise(c.getVehicleId(), c.getDeviceId(), null, type, sev, message, null, null, null, Instant.now());
        audit.record("CAMERA_ALERT", "VehicleCamera", c.getId(), type + ": " + message);
        notifier.notifyAdmins(c.getId(), message);
    }

    private static String describe(VehicleAlert.AlertType t) {
        return switch (t) {
            case STORAGE_ERROR -> "storage is unavailable or damaged";
            case VIDEO_SIGNAL_LOST -> "video signal lost";
            case POWER_LOST -> "device power lost";
            case STORAGE_TAMPER -> "storage removal detected";
            case CAMERA_OFFLINE -> "disconnected";
            case CAMERA_RECONNECTED -> "reconnected";
            default -> t.name();
        };
    }

    private static String label(VehicleCamera c) {
        return "Camera " + (c.getCameraName() != null && !c.getCameraName().isBlank() ? c.getCameraName() : c.getCameraType())
                + " (vehicle " + c.getVehicleId() + ")";
    }

    private VehicleCamera requireOnVehicle(long vehicleId, long cameraId) {
        VehicleCamera c = cameras.findById(cameraId).orElseThrow(() -> NotFoundException.of("VehicleCamera", cameraId));
        if (!c.getVehicleId().equals(vehicleId)) {
            throw NotFoundException.of("VehicleCamera", cameraId);
        }
        return c;
    }

    private static String providerId(VehicleCamera c) {
        return c.getProviderCameraId() != null ? c.getProviderCameraId() : String.valueOf(c.getId());
    }

    public record TestResult(boolean online, String provider, Instant checkedAt, String message) {
    }
}
