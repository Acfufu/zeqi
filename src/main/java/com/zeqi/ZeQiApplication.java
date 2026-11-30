package com.zeqi;

import com.zeqi.application.config.ZeQiRuntimeBootstrap;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 择栖（ZeQi）应用程序启动类
 */
@SpringBootApplication(scanBasePackages = "com.zeqi")
@EnableScheduling
@EnableAsync
public class ZeQiApplication {
    public static void main(String[] args) {
        ZeQiRuntimeBootstrap.applyDefaults(args);
        SpringApplication.run(ZeQiApplication.class, args);
    }
}