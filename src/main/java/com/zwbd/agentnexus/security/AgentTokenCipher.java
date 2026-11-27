package com.zwbd.agentnexus.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/** Recoverable credentials, authenticated against their token ID. */
@Component
public class AgentTokenCipher {
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public AgentTokenCipher(@Value("${agent.token-encryption-key:${jwt.secret}}") String secret) {
        try {
            key = new SecretKeySpec(MessageDigest.getInstance("SHA-256").digest(
                    ("agent-token-encryption:v1:" + secret).getBytes(StandardCharsets.UTF_8)), "AES");
        } catch (Exception e) {
            throw new IllegalStateException("无法初始化凭证加密", e);
        }
    }

    public String encrypt(String id, String token) {
        try {
            byte[] nonce = new byte[12];
            random.nextBytes(nonce);
            Cipher cipher = cipher(Cipher.ENCRYPT_MODE, id, nonce);
            return Base64.getEncoder().encodeToString(nonce) + ":"
                    + Base64.getEncoder().encodeToString(cipher.doFinal(token.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("无法保存接入凭证", e);
        }
    }

    public String decrypt(String id, String encrypted) {
        try {
            String[] parts = encrypted.split(":", 2);
            Cipher cipher = cipher(Cipher.DECRYPT_MODE, id, Base64.getDecoder().decode(parts[0]));
            return new String(cipher.doFinal(Base64.getDecoder().decode(parts[1])), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("无法读取接入凭证，请检查凭证加密密钥", e);
        }
    }

    private Cipher cipher(int mode, String id, byte[] nonce) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(128, nonce));
        cipher.updateAAD(id.getBytes(StandardCharsets.UTF_8));
        return cipher;
    }
}
