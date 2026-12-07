package com.zeqi.application.service;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.zeqi.application.entity.ConfigEntity;
import com.zeqi.application.mapper.ConfigMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class ConfigDisclaimerTest {

    private ConfigMapper configMapper;
    private ConfigService configService;
    private Map<String, ConfigEntity> store;
    private long seq;

    @BeforeAll
    static void initTableInfo() {
        MybatisConfiguration cfg = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(cfg, "");
        TableInfoHelper.initTableInfo(assistant, ConfigEntity.class);
    }

    @BeforeEach
    void setUp() {
        store = new LinkedHashMap<>();
        seq = 1L;
        configMapper = mock(ConfigMapper.class);

        when(configMapper.selectOne(any(LambdaQueryWrapper.class))).thenAnswer(inv -> {
            LambdaQueryWrapper<ConfigEntity> wrapper = inv.getArgument(0);
            wrapper.getSqlSegment();
            Map<String, Object> params = wrapper.getParamNameValuePairs();
            Object key = params.values().stream().findFirst().orElse(null);
            return key != null ? store.get(String.valueOf(key)) : null;
        });
        when(configMapper.insert(any(ConfigEntity.class))).thenAnswer(inv -> {
            ConfigEntity entity = inv.getArgument(0);
            entity.setId(seq++);
            store.put(entity.getConfigKey(), entity);
            return 1;
        });
        when(configMapper.updateById(any(ConfigEntity.class))).thenAnswer(inv -> {
            ConfigEntity entity = inv.getArgument(0);
            store.put(entity.getConfigKey(), entity);
            return 1;
        });
        when(configMapper.update(any(), any())).thenReturn(0);

        configService = new ConfigService(configMapper, null, null, null, null);
    }

    @Test
    void freshDatabaseReportsDisclaimerNotAccepted() {
        Map<String, Object> status = configService.getDisclaimerStatus();
        assertEquals(ConfigService.DISCLAIMER_CURRENT_VERSION, status.get("requiredVersion"));
        assertNull(status.get("acceptedVersion"));
        assertEquals(Boolean.FALSE, status.get("accepted"));
        assertNull(status.get("acceptedAt"));
    }

    @Test
    void acceptDisclaimerPersistsVersionAndTimestamp() {
        Map<String, Object> accepted = configService.acceptDisclaimer(null);
        assertEquals(Boolean.TRUE, accepted.get("accepted"));
        assertEquals(ConfigService.DISCLAIMER_CURRENT_VERSION, accepted.get("acceptedVersion"));
        assertNotNull(accepted.get("acceptedAt"));

        Map<String, Object> status = configService.getDisclaimerStatus();
        assertEquals(Boolean.TRUE, status.get("accepted"));
        assertEquals(ConfigService.DISCLAIMER_CURRENT_VERSION, status.get("acceptedVersion"));
        assertEquals(accepted.get("acceptedAt"), status.get("acceptedAt"));
    }

    @Test
    void staleVersionIsRejectedAndOldStoredVersionRequiresReacceptance() {
        assertThrows(IllegalArgumentException.class, () -> configService.acceptDisclaimer("v0"));
        assertTrue(store.isEmpty());

        ConfigEntity old = new ConfigEntity();
        old.setId(1L);
        old.setConfigKey(ConfigService.KEY_DISCLAIMER_ACCEPTED_VERSION);
        old.setConfigValue("v0");
        store.put(old.getConfigKey(), old);

        Map<String, Object> status = configService.getDisclaimerStatus();
        assertEquals(Boolean.FALSE, status.get("accepted"));
        assertEquals("v0", status.get("acceptedVersion"));
        assertNull(status.get("acceptedAt"));
    }
}
