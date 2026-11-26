package com.sasimilkservice.vehicle.api;

import com.sasimilkservice.vehicle.camera.CameraStreamService;
import com.sasimilkservice.vehicle.camera.CameraStreamingProperties;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.Map;

/**
 * Called by the media server (MediaMTX "http" authentication) before it lets anyone publish or read a stream.
 * Viewers are allowed only with a live session token; cameras / DVRs publish with the shared publish secret.
 * Everything else — including the media server's own API — is refused here and configured locally in the media
 * server. Keep this endpoint reachable only from the media server's network.
 */
@RestController
@RequestMapping("/api/v1/media")
public class MediaAuthController {

    private final CameraStreamService streams;
    private final CameraStreamingProperties props;

    public MediaAuthController(CameraStreamService streams, CameraStreamingProperties props) {
        this.streams = streams;
        this.props = props;
    }

    @PostMapping("/auth")
    public ResponseEntity<Void> auth(@RequestBody Map<String, Object> body) {
        String action = str(body.get("action"));
        String path = str(body.get("path"));
        boolean ok = switch (action) {
            case "read", "playback" -> streams.mayRead(queryParam(str(body.get("query")), "token"), path);
            case "publish" -> {
                String secret = props.mediamtx().publishSecret();
                yield secret != null && !secret.isBlank() && constantTimeEquals(secret, str(body.get("password")));
            }
            default -> false;
        };
        return ResponseEntity.status(ok ? HttpStatus.OK : HttpStatus.UNAUTHORIZED).build();
    }

    private static String str(Object o) {
        return o == null ? "" : o.toString();
    }

    private static String queryParam(String query, String name) {
        Map<String, String> m = new HashMap<>();
        for (String kv : query.split("&")) {
            int i = kv.indexOf('=');
            if (i > 0) {
                m.put(kv.substring(0, i), URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8));
            }
        }
        return m.get(name);
    }

    private static boolean constantTimeEquals(String a, String b) {
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }
}
