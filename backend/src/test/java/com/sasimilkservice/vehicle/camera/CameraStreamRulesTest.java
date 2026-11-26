package com.sasimilkservice.vehicle.camera;

import com.sasimilkservice.vehicle.domain.CameraStreamSession.Quality;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class CameraStreamRulesTest {

    @Test
    void weakLinkStepsQualityDownOneLevel() {
        assertEquals(Quality.HIGH, CameraStreamService.suggestLower(Quality.FULL_HD, new BigDecimal("6"), 100));
        assertEquals(Quality.LOW, CameraStreamService.suggestLower(Quality.MEDIUM, null, 900));
    }

    @Test
    void healthyOrAlreadyLowestLinkIsLeftAlone() {
        assertNull(CameraStreamService.suggestLower(Quality.HIGH, new BigDecimal("1"), 200));
        assertNull(CameraStreamService.suggestLower(Quality.LOW, new BigDecimal("20"), 2000));
        assertNull(CameraStreamService.suggestLower(Quality.HIGH, null, null));
    }

    @Test
    void tokenHashIsStableAndNotTheToken() {
        String h = CameraStreamService.hash("abc");
        assertEquals(h, CameraStreamService.hash("abc"));
        assertNotEquals("abc", h);
        assertEquals(64, h.length());
    }

    @Test
    void defaultsAreLowBandwidthAndKeysAreCaseInsensitive() {
        CameraStreamingProperties p = new CameraStreamingProperties(null, null, null, null, null, null, null, null,
                null, null, Map.of("low", 300),
                new CameraStreamingProperties.MediaMtx(null, null, null, null, Map.of("low", "_sub")));
        assertEquals(300, p.bitrateOf("LOW"));
        assertEquals("_sub", p.mediamtx().qualityPaths().get("LOW"));
        assertEquals(java.time.Duration.ofSeconds(90), p.idleTimeout());
        assertEquals(5, p.maxViewersPerCamera());
    }
}
