package com.sasimilkservice.vehicle.service;

import com.sasimilkservice.audit.spi.AuditRecorder;
import com.sasimilkservice.common.error.BusinessRuleException;
import com.sasimilkservice.common.error.NotFoundException;
import com.sasimilkservice.vehicle.domain.VehicleCamera;
import com.sasimilkservice.vehicle.domain.VehicleDevice;
import com.sasimilkservice.vehicle.provider.VehicleCameraProvider;
import com.sasimilkservice.vehicle.provider.VehicleCameraProvider.CameraStatus;
import com.sasimilkservice.vehicle.provider.VehicleCameraProvider.LiveStreamInfo;
import com.sasimilkservice.vehicle.provider.VehicleCameraProvider.PlaybackInfo;
import com.sasimilkservice.vehicle.provider.VehicleCameraProvider.RecordingSummary;
import com.sasimilkservice.vehicle.repository.VehicleCameraRepository;
import com.sasimilkservice.vehicle.repository.VehicleDeviceRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Camera master data plus a thin, audited pass-through to
 * {@link VehicleCameraProvider}. Every live-view request is audited here so
 * it is recorded regardless of which controller/entry point calls it.
 */
@Service
@Transactional(readOnly = true)
public class VehicleCameraService {

    private final VehicleCameraRepository cameras;
    private final VehicleDeviceRepository devices;
    private final VehicleCameraProvider provider;
    private final AuditRecorder audit;
    private final com.sasimilkservice.vehicle.camera.CameraStreamService streams;

    public VehicleCameraService(VehicleCameraRepository cameras, VehicleDeviceRepository devices,
                                VehicleCameraProvider provider, AuditRecorder audit,
                                com.sasimilkservice.vehicle.camera.CameraStreamService streams) {
        this.cameras = cameras;
        this.devices = devices;
        this.provider = provider;
        this.audit = audit;
        this.streams = streams;
    }

    public List<VehicleCamera> camerasOf(long vehicleId) {
        return cameras.findByVehicleId(vehicleId).stream()
                .filter(c -> c.getStatus() != VehicleCamera.Status.REMOVED).toList();
    }

    public VehicleCamera require(long id) {
        return cameras.findById(id).orElseThrow(() -> NotFoundException.of("VehicleCamera", id));
    }

    /** What an administrator can set on a camera. {@code deviceId} is the GPS/DVR unit the camera is wired to. */
    public record CameraInput(Long deviceId, VehicleCamera.CameraType cameraType, Short cameraChannel,
                              String cameraName, String providerCameraId, String manufacturer, String model,
                              String serialNumber, VehicleCamera.StreamProtocol streamProtocol, String resolution,
                              VehicleCamera.VideoCodec videoCodec, java.time.LocalDate installedOn,
                              VehicleCamera.Status status) {
    }

    @Transactional
    public VehicleCamera register(long vehicleId, CameraInput in) {
        VehicleCamera c = new VehicleCamera();
        c.setVehicleId(vehicleId);
        apply(c, vehicleId, in);
        c = cameras.save(c);
        audit.record("VEHICLE_CAMERA_REGISTERED", "Vehicle", vehicleId,
                c.getCameraType() + " camera registered (" + c.getId() + ")");
        return c;
    }

    @Transactional
    public VehicleCamera update(long vehicleId, long cameraId, CameraInput in) {
        VehicleCamera c = requireOnVehicle(vehicleId, cameraId);
        if (c.getStatus() == VehicleCamera.Status.REMOVED) {
            throw new BusinessRuleException("This camera has been removed");
        }
        apply(c, vehicleId, in);
        audit.record("VEHICLE_CAMERA_UPDATED", "VehicleCamera", cameraId, "Camera " + cameraId + " details changed");
        if (c.getStatus() != VehicleCamera.Status.ACTIVE) {
            streams.endAllFor(cameraId, com.sasimilkservice.vehicle.domain.CameraStreamSession.EndReason.CAMERA_REMOVED);
        }
        return c;
    }

    /** Removing keeps the history (sessions, usage, alerts) — the camera is retired, not deleted. */
    @Transactional
    public void remove(long vehicleId, long cameraId) {
        VehicleCamera c = requireOnVehicle(vehicleId, cameraId);
        c.setStatus(VehicleCamera.Status.REMOVED);
        c.setCameraChannel(null); // frees the channel for a replacement camera
        streams.endAllFor(cameraId, com.sasimilkservice.vehicle.domain.CameraStreamSession.EndReason.CAMERA_REMOVED);
        audit.record("VEHICLE_CAMERA_REMOVED", "VehicleCamera", cameraId, "Camera " + cameraId + " removed from vehicle " + vehicleId);
    }

    private void apply(VehicleCamera c, long vehicleId, CameraInput in) {
        if (in.deviceId() != null) {
            VehicleDevice d = devices.findById(in.deviceId())
                    .orElseThrow(() -> NotFoundException.of("VehicleDevice", in.deviceId()));
            if (!Objects.equals(d.getVehicleId(), vehicleId)) {
                throw new BusinessRuleException("This device is not attached to this vehicle");
            }
            c.setDeviceId(in.deviceId());
        }
        if (c.getDeviceId() == null) {
            throw new BusinessRuleException("Choose the device this camera is connected to");
        }
        if (in.cameraType() != null) {
            c.setCameraType(in.cameraType());
        }
        c.setCameraChannel(in.cameraChannel());
        c.setCameraName(blank(in.cameraName()));
        c.setProviderCameraId(blank(in.providerCameraId()));
        c.setManufacturer(blank(in.manufacturer()));
        c.setModel(blank(in.model()));
        c.setSerialNumber(blank(in.serialNumber()));
        c.setStreamProtocol(in.streamProtocol());
        c.setResolution(blank(in.resolution()));
        c.setVideoCodec(in.videoCodec());
        c.setInstalledOn(in.installedOn());
        if (in.status() != null && in.status() != VehicleCamera.Status.REMOVED) {
            c.setStatus(in.status());
        }
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    public CameraStatus statusOf(long vehicleId, long cameraId) {
        return provider.getCameraStatus(providerId(requireOnVehicle(vehicleId, cameraId)));
    }

    /** Every call is audited — this is the only path the live-stream reference can leave through. */
    @Transactional
    public Optional<LiveStreamInfo> liveStream(long vehicleId, long cameraId) {
        VehicleCamera c = requireOnVehicle(vehicleId, cameraId);
        Optional<LiveStreamInfo> stream = provider.getLiveStream(providerId(c));
        audit.record("VEHICLE_CAMERA_LIVE_VIEWED", "VehicleCamera", cameraId,
                "Live view requested for vehicle " + vehicleId + " (" + c.getCameraType() + ")");
        return stream;
    }

    public List<RecordingSummary> recordings(long vehicleId, long cameraId, Instant from, Instant to) {
        VehicleCamera c = requireOnVehicle(vehicleId, cameraId);
        return provider.getRecordingList(providerId(c), from, to);
    }

    @Transactional
    public Optional<PlaybackInfo> playback(long vehicleId, long cameraId, Instant from, Instant to) {
        VehicleCamera c = requireOnVehicle(vehicleId, cameraId);
        Optional<PlaybackInfo> pb = provider.getPlayback(providerId(c), from, to);
        audit.record("VEHICLE_CAMERA_PLAYBACK_VIEWED", "VehicleCamera", cameraId,
                "Playback requested for vehicle " + vehicleId + " (" + from + " to " + to + ")");
        return pb;
    }

    private VehicleCamera requireOnVehicle(long vehicleId, long cameraId) {
        VehicleCamera c = require(cameraId);
        if (!Objects.equals(c.getVehicleId(), vehicleId)) {
            throw NotFoundException.of("VehicleCamera", cameraId);
        }
        return c;
    }

    private static String providerId(VehicleCamera c) {
        return c.getProviderCameraId() != null ? c.getProviderCameraId() : String.valueOf(c.getId());
    }
}
