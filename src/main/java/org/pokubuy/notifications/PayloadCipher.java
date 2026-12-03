package org.pokubuy.notifications;

import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;

@Component
final class PayloadCipher {
    private static final int NONCE_BYTES = 12;
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();
    private final ObjectMapper json;

    PayloadCipher(NotificationSettings settings, ObjectMapper json) {
        byte[] decodedKey = Base64.getDecoder().decode(settings.encryptionKey());
        if (decodedKey.length != 32) {
            throw new IllegalArgumentException("notifications.encryption-key must contain 32 Base64-encoded bytes");
        }
        this.key = new SecretKeySpec(decodedKey, "AES");
        this.json = json;
    }

    byte[] encrypt(NotificationEvent event) {
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        try {
            byte[] encrypted = cipher(Cipher.ENCRYPT_MODE, event.eventId(), nonce)
                    .doFinal(json.writeValueAsBytes(event));
            return ByteBuffer.allocate(nonce.length + encrypted.length).put(nonce).put(encrypted).array();
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Cannot encrypt notification", exception);
        }
    }

    NotificationEvent decrypt(UUID id, byte[] payload) {
        ByteBuffer buffer = ByteBuffer.wrap(payload);
        byte[] nonce = new byte[NONCE_BYTES];
        buffer.get(nonce);
        try {
            byte[] decrypted = cipher(Cipher.DECRYPT_MODE, id, nonce)
                    .doFinal(payload, NONCE_BYTES, buffer.remaining());
            return json.readValue(decrypted, NotificationEvent.class);
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException("Cannot decrypt notification " + id, exception);
        }
    }

    private Cipher cipher(int mode, UUID id, byte[] nonce) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(128, nonce));
        cipher.updateAAD(id.toString().getBytes(StandardCharsets.US_ASCII));
        return cipher;
    }
}
