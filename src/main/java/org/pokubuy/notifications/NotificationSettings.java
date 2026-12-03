package org.pokubuy.notifications;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("notifications")
record NotificationSettings(
        @NotBlank @Email String from,
        @NotBlank @Pattern(regexp = "[a-zA-Z0-9]+(?:[a-zA-Z0-9-]*[a-zA-Z0-9])?(?:\\.[a-zA-Z0-9]+(?:[a-zA-Z0-9-]*[a-zA-Z0-9])?)+")
        String accountHost,
        @NotBlank String encryptionKey,
        @NotBlank @Size(min = 32) String bounceToken
) {}
