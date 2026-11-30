package com.zeqi.application.update;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;

/**
 * 择栖（ZeQi）自更新信任锚点与 Ed25519 / SHA-256 密码学校验工具（纯 JDK 21 原生实现）。
 * <p>
 * 生产公钥与 {@code desktop/src-tauri/src/updater.rs} 中的硬编码 32 字节公钥完全一致，
 * 任何外部配置或 HTTP 参数均不可覆盖生产信任根。
 */
public final class UpdateTrustAnchor {

    /**
     * 后端向 Tauri 桌面壳传递「立即应用已校验更新并重启」的专用退出码。
     */
    public static final int EXIT_CODE_APPLY_UPDATE = 42;

    /**
     * 生产环境 Ed25519 原始 32 字节公钥（Hex / Base64 双格式对应同一把公钥）。
     */
    public static final String PRODUCTION_PUBLIC_KEY_HEX =
            "94b5b312f441ff6cb719f09f798e38d416987d7d10690f15aae14a391156d56a";

    public static final String PRODUCTION_PUBLIC_KEY_BASE64 =
            "lLWzEvRB/2y3GfCfeY441BaYfX0QaQ8VquFKORFW1Wo=";

    // RFC 8410 Ed25519 SubjectPublicKeyInfo 固定 12 字节 ASN.1 前缀
    private static final byte[] ED25519_X509_PREFIX = new byte[]{
            0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00
    };

    private static final PublicKey PRODUCTION_PUBLIC_KEY = toJdkPublicKey(
            HexFormat.of().parseHex(PRODUCTION_PUBLIC_KEY_HEX)
    );

    private UpdateTrustAnchor() {
    }

    public static PublicKey productionPublicKey() {
        return PRODUCTION_PUBLIC_KEY;
    }

    /**
     * 将原始 32 字节（或 64 位 Hex / Base64 编码）Ed25519 公钥转换为 JDK PublicKey。
     */
    public static PublicKey decodePublicKey(String hexOrBase64) {
        if (hexOrBase64 == null || hexOrBase64.isBlank()) {
            throw new IllegalArgumentException("Ed25519 公钥不能为空");
        }
        String s = hexOrBase64.trim();
        byte[] raw;
        if (s.matches("^[0-9a-fA-F]{64}$")) {
            raw = HexFormat.of().parseHex(s);
        } else {
            byte[] decoded = Base64.getDecoder().decode(s);
            if (decoded.length == 32) {
                raw = decoded;
            } else if (decoded.length == 44 && Arrays.equals(decoded, 0, 12, ED25519_X509_PREFIX, 0, 12)) {
                raw = Arrays.copyOfRange(decoded, 12, 44);
            } else {
                throw new IllegalArgumentException("无效的 Ed25519 公钥长度: " + decoded.length);
            }
        }
        return toJdkPublicKey(raw);
    }

    public static PublicKey toJdkPublicKey(byte[] raw32) {
        if (raw32 == null || raw32.length != 32) {
            throw new IllegalArgumentException("Ed25519 原始公钥必须为 32 字节");
        }
        try {
            byte[] x509 = new byte[44];
            System.arraycopy(ED25519_X509_PREFIX, 0, x509, 0, 12);
            System.arraycopy(raw32, 0, x509, 12, 32);
            return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(x509));
        } catch (Exception e) {
            throw new IllegalStateException("初始化 Ed25519 公钥失败", e);
        }
    }

    public static byte[] extractRawPublicKey(PublicKey publicKey) {
        byte[] x509 = publicKey.getEncoded();
        if (x509.length != 44 || !Arrays.equals(x509, 0, 12, ED25519_X509_PREFIX, 0, 12)) {
            throw new IllegalStateException("非预期的 Ed25519 X.509 公钥编码");
        }
        return Arrays.copyOfRange(x509, 12, 44);
    }

    /**
     * 校验原始清单字节与 Base64 编码的 64 字节 Ed25519 签名。
     */
    public static boolean verifyEd25519Base64(PublicKey publicKey, byte[] payload, String signatureBase64) {
        if (publicKey == null || payload == null || payload.length == 0 || signatureBase64 == null || signatureBase64.isBlank()) {
            return false;
        }
        try {
            byte[] rawSig = Base64.getDecoder().decode(signatureBase64.trim());
            if (rawSig.length != 64) {
                return false;
            }
            Signature verifier = Signature.getInstance("Ed25519");
            verifier.initVerify(publicKey);
            verifier.update(payload);
            return verifier.verify(rawSig);
        } catch (Exception e) {
            return false;
        }
    }

    public static String sha256Hex(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 计算失败", e);
        }
    }

    public static String sha256Hex(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(bytes));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 计算失败", e);
        }
    }

    public static boolean isValidSha256Hex(String value) {
        return value != null && value.trim().matches("^[0-9a-fA-F]{64}$");
    }

    public static boolean sha256Matches(String actualHex, String expectedHex) {
        if (!isValidSha256Hex(actualHex) || !isValidSha256Hex(expectedHex)) {
            return false;
        }
        return MessageDigest.isEqual(
                actualHex.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII),
                expectedHex.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.US_ASCII)
        );
    }
}
