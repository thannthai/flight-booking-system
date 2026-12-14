package com.thanh.backend.notification.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Component
@ConfigurationProperties("app.notification")
@Getter
@Setter
public class NotificationProperties {
    private boolean enabled = true;
    private String from = "";
    private int batchSize = 5;
    private int maxAttempts = 5;
    private Duration lease = Duration.ofMinutes(2);
    private Duration initialBackoff = Duration.ofSeconds(15);
}
