package com.zeqi.application.controller;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.info.BuildProperties;
import org.springframework.http.ResponseEntity;

import java.time.Instant;
import java.util.Map;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class HealthControllerTest {

    @Test
    void healthReturnsBuildPropertiesVersionWhenAvailable() {
        Properties props = new Properties();
        props.setProperty("version", "1.0.0");
        props.setProperty("time", "2026-11-27T04:00:00Z");
        BuildProperties buildProperties = new BuildProperties(props);

        ObjectProvider<BuildProperties> provider = new ObjectProvider<>() {
            @Override
            public BuildProperties getObject(Object... args) {
                return buildProperties;
            }

            @Override
            public BuildProperties getIfAvailable() {
                return buildProperties;
            }

            @Override
            public BuildProperties getIfUnique() {
                return buildProperties;
            }

            @Override
            public BuildProperties getObject() {
                return buildProperties;
            }
        };

        HealthController controller = new HealthController(provider, "0.0.1-fallback", "择栖 (ZeQi)", "良禽择善木而栖");
        ResponseEntity<Map<String, Object>> res = controller.health();
        Map<String, Object> body = res.getBody();

        assertNotNull(body);
        assertEquals("UP", body.get("status"));
        assertEquals("ZeQi", body.get("service"));
        assertEquals("择栖 (ZeQi)", body.get("brand"));
        assertEquals("良禽择善木而栖", body.get("slogan"));
        assertEquals("1.0.0", body.get("version"));
        assertEquals(Instant.parse("2026-11-27T04:00:00Z").toString(), body.get("buildTime"));
    }

    @Test
    void healthFallsBackToConfiguredVersionWithoutBuildProperties() {
        ObjectProvider<BuildProperties> emptyProvider = new ObjectProvider<>() {
            @Override
            public BuildProperties getObject(Object... args) {
                return null;
            }

            @Override
            public BuildProperties getIfAvailable() {
                return null;
            }

            @Override
            public BuildProperties getIfUnique() {
                return null;
            }

            @Override
            public BuildProperties getObject() {
                return null;
            }
        };

        HealthController controller = new HealthController(emptyProvider, "1.0.0", "择栖 (ZeQi)", "良禽择善木而栖");
        Map<String, Object> body = controller.health().getBody();

        assertNotNull(body);
        assertEquals("1.0.0", body.get("version"));
        assertNull(body.get("buildTime"));
    }
}
