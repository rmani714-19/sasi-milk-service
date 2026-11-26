package com.sasimilkservice.vehicle.camera;

import com.sasimilkservice.notification.spi.NotificationPublisher;
import com.sasimilkservice.notification.spi.NotificationPublisher.NotificationRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * Sends a camera alert to the administrators' phones (SMS / WhatsApp, as far as those channels are enabled).
 * The in-app alert is the vehicle alert itself, raised by the caller. A failure here must never undo the alert.
 */
@Component
public class CameraAlertNotifier {

    private static final Logger log = LoggerFactory.getLogger(CameraAlertNotifier.class);

    private final NotificationPublisher notifications;
    private final CameraStreamingProperties props;

    public CameraAlertNotifier(NotificationPublisher notifications, CameraStreamingProperties props) {
        this.notifications = notifications;
        this.props = props;
    }

    public void notifyAdmins(long cameraId, String message) {
        for (String mobile : props.alertRecipients()) {
            try {
                notifications.publish(new NotificationRequest("CAMERA_ALERT", "CAMERA_ALERT", null, mobile,
                        "VehicleCamera", cameraId, Map.of("message", message)));
            } catch (RuntimeException e) {
                log.warn("could not queue camera alert for {}: {}", mobile, e.toString());
            }
        }
    }
}
