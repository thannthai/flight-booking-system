package com.thanh.backend.notification.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods = false)
class NotificationSchedulingConfiguration {
    // SMTP must not occupy the scheduler used for booking expiry.
    @Bean(defaultCandidate = false)
    ThreadPoolTaskScheduler ticketEmailScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("ticket-email-");
        return scheduler;
    }
}
