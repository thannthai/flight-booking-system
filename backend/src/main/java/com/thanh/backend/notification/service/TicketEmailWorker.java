package com.thanh.backend.notification.service;

import com.thanh.backend.notification.config.NotificationProperties;
import com.thanh.backend.notification.repository.NotificationDeliveryStore;
import com.thanh.backend.notification.repository.NotificationDeliveryStore.Delivery;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.mail.MessagingException;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

@Component
@RequiredArgsConstructor
public class TicketEmailWorker {
    private final NotificationDeliveryStore store;
    private final NotificationProperties properties;
    private final ObjectProvider<JavaMailSender> senders;
    private final Environment environment;
    private final MeterRegistry metrics;

    @Scheduled(scheduler = "ticketEmailScheduler", fixedDelayString = "${app.notification.poll-interval:PT5S}",
               initialDelayString = "${app.notification.poll-interval:PT5S}")
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void poll() {
        if (!properties.isEnabled() || !StringUtils.hasText(properties.getFrom())
                || !StringUtils.hasText(environment.getProperty("spring.mail.host"))) {
            return;
        }
        JavaMailSender sender = senders.getIfAvailable();
        if (sender == null) return;

        int maxAttempts = Math.clamp(properties.getMaxAttempts(), 1, 20);
        int batchSize = Math.clamp(properties.getBatchSize(), 1, 50);
        for (Delivery delivery : store.claim(batchSize, maxAttempts, properties.getLease())) {
            if (delivery.exhausted()) {
                count("failed");
            } else if (store.renew(delivery, properties.getLease())) {
                deliver(sender, delivery, maxAttempts);
            }
        }
    }

    private void deliver(JavaMailSender sender, Delivery delivery, int maxAttempts) {
        try {
            var message = sender.createMimeMessage();
            var helper = new MimeMessageHelper(message, true, StandardCharsets.UTF_8.name());
            helper.setValidateAddresses(true);
            helper.setFrom(properties.getFrom());
            helper.setTo(delivery.recipient());
            helper.setSubject("Vé điện tử của bạn · Skyway");
            helper.setText(delivery.text(), delivery.html());
            message.setHeader("Message-ID", "<ticket-issued-%d@skyway.invalid>".formatted(delivery.id()));
            sender.send(message);
        } catch (MessagingException | MailException failure) {
            // SMTP exceptions can include recipient addresses. Persist only a fixed error code.
            boolean retry = delivery.attempt() < maxAttempts;
            Duration backoff = properties.getInitialBackoff().multipliedBy(1L << (delivery.attempt() - 1));
            if (store.failed(delivery, retry, backoff)) count(retry ? "retry" : "failed");
            return;
        }
        if (store.sent(delivery)) count("sent");
    }

    private void count(String outcome) {
        metrics.counter("notification." + outcome).increment();
    }
}
