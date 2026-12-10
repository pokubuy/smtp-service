package org.pokubuy.notifications;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.net.URI;
import java.util.UUID;

record NotificationEvent(
        @NotNull UUID eventId,
        @NotNull NotificationType type,
        @NotBlank @Email @Size(max = 254) String recipient,
        @Size(max = 120) String reference,
        @Size(max = 120) String status,
        @Size(max = 2048) String actionUrl,
        @Size(max = 240) String details,
        RelayedMail relayedMail
) {
    NotificationEvent(UUID eventId, NotificationType type, String recipient, String reference,
                      String status, String actionUrl, String details) {
        this(eventId, type, recipient, reference, status, actionUrl, details, null);
    }

    void validateContent(String accountHost) {
        switch (type) {
            case ACCOUNT_REGISTERED, PASSWORD_RESET -> validateAccountLink(accountHost);
            case ACCOUNT_CREATED, ACCOUNT_CONFIRMED -> {}
            case ORDER_STATUS_CHANGED, SUPPORT_STATUS_CHANGED, LISTING_MODERATED -> {
                requireValue(reference, "reference");
                requireValue(status, "status");
            }
            default -> requireValue(reference, "reference");
        }
    }

    private void validateAccountLink(String accountHost) {
        requireValue(actionUrl, "actionUrl");
        URI link = URI.create(actionUrl);
        if (!"https".equalsIgnoreCase(link.getScheme())
                || !accountHost.equalsIgnoreCase(link.getHost())
                || link.getRawUserInfo() != null
                || (link.getPort() != -1 && link.getPort() != 443)) {
            throw new IllegalArgumentException("actionUrl must use the configured HTTPS account host");
        }
    }

    private static void requireValue(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " is required for this event type");
        }
    }

    record RelayedMail(long notificationId, String subject, String body) {}
}
