import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;

/**
 * 择栖（ZeQi）更新清单 Ed25519 密钥与签名工具（纯 JDK 21 零外部依赖）。
 * <p>
 * 用法：
 * <ul>
 *     <li>{@code java scripts/SignUpdateManifest.java keygen <privateKeyPath> [publicKeyOutPath]}</li>
 *     <li>{@code java scripts/SignUpdateManifest.java sign <privateKeyPath> <manifestPath> <sigOutPath>}</li>
 *     <li>{@code java scripts/SignUpdateManifest.java verify <publicKeyHexOrBase64> <manifestPath> <sigPath>}</li>
 *     <li>{@code java scripts/SignUpdateManifest.java sha256 <filePath>}</li>
 * </ul>
 * <p>
 * 公钥输出为 RFC 8032 / Ed25519 原始 32 字节（Hex 与 Base64），可直接同时供 Java 后端与 Rust ed25519-dalek 使用。
 */
public class SignUpdateManifest {

    private static final String PEM_PRIVATE_BEGIN = "-----BEGIN ZEQI ED25519 PRIVATE KEY-----";
    private static final String PEM_PRIVATE_END = "-----END ZEQI ED25519 PRIVATE KEY-----";

    // RFC 8410 Ed25519 SubjectPublicKeyInfo 固定 12 字节前缀（后接 32 字节原始公钥）
    private static final byte[] ED25519_X509_PREFIX = new byte[]{
            0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00
    };

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            printUsage();
            System.exit(1);
        }
        String cmd = args[0].trim().toLowerCase();
        switch (cmd) {
            case "keygen" -> {
                if (args.length < 2) {
                    printUsage();
                    System.exit(1);
                }
                Path privatePath = Path.of(args[1]).toAbsolutePath().normalize();
                Path publicOutPath = args.length >= 3 ? Path.of(args[2]).toAbsolutePath().normalize() : null;
                handleKeygen(privatePath, publicOutPath);
            }
            case "sign" -> {
                if (args.length < 4) {
                    printUsage();
                    System.exit(1);
                }
                handleSign(
                        Path.of(args[1]).toAbsolutePath().normalize(),
                        Path.of(args[2]).toAbsolutePath().normalize(),
                        Path.of(args[3]).toAbsolutePath().normalize()
                );
            }
            case "verify" -> {
                if (args.length < 4) {
                    printUsage();
                    System.exit(1);
                }
                handleVerify(
                        args[1].trim(),
                        Path.of(args[2]).toAbsolutePath().normalize(),
                        Path.of(args[3]).toAbsolutePath().normalize()
                );
            }
            case "sha256" -> {
                if (args.length < 2) {
                    printUsage();
                    System.exit(1);
                }
                System.out.println(sha256Hex(Path.of(args[1]).toAbsolutePath().normalize()));
            }
            default -> {
                printUsage();
                System.exit(1);
            }
        }
    }

    private static void handleKeygen(Path privatePath, Path publicOutPath) throws Exception {
        assertDistinctOutput(publicOutPath, privatePath);
        if (Files.exists(privatePath, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalStateException("私钥文件已存在，为防误覆盖已中止生成: " + privatePath);
        }
        if (publicOutPath != null && Files.exists(publicOutPath, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalStateException("公钥输出文件已存在，请选择新的文件");
        }
        if (privatePath.getParent() != null) {
            Files.createDirectories(privatePath.getParent());
        }

        KeyPairGenerator kpg = KeyPairGenerator.getInstance("Ed25519");
        KeyPair kp = kpg.generateKeyPair();

        byte[] pkcs8 = kp.getPrivate().getEncoded();
        String pem = PEM_PRIVATE_BEGIN + "\n"
                + Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII)).encodeToString(pkcs8) + "\n"
                + PEM_PRIVATE_END + "\n";
        Files.writeString(privatePath, pem, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);

        byte[] rawPub = extractRawPublicKey(kp.getPublic());
        String pubHex = HexFormat.of().formatHex(rawPub);
        String pubB64 = Base64.getEncoder().encodeToString(rawPub);

        if (publicOutPath != null) {
            if (publicOutPath.getParent() != null) {
                Files.createDirectories(publicOutPath.getParent());
            }
            String pubDoc = "PUBLIC_KEY_HEX=" + pubHex + "\nPUBLIC_KEY_BASE64=" + pubB64 + "\n";
            Files.writeString(publicOutPath, pubDoc, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        }

        System.out.println("PRIVATE_KEY_SAVED=" + privatePath);
        System.out.println("PUBLIC_KEY_HEX=" + pubHex);
        System.out.println("PUBLIC_KEY_BASE64=" + pubB64);
    }

    private static void handleSign(Path privatePath, Path manifestPath, Path sigOutPath) throws Exception {
        if (!Files.isRegularFile(privatePath)) {
            throw new IllegalArgumentException("签名私钥不存在: " + privatePath);
        }
        if (!Files.isRegularFile(manifestPath)) {
            throw new IllegalArgumentException("待签名清单不存在: " + manifestPath);
        }
        assertDistinctOutput(sigOutPath, privatePath, manifestPath);

        PrivateKey privateKey = loadPrivateKey(privatePath);
        byte[] manifestBytes = Files.readAllBytes(manifestPath);

        Signature sig = Signature.getInstance("Ed25519");
        sig.initSign(privateKey);
        sig.update(manifestBytes);
        byte[] rawSig = sig.sign();
        if (rawSig.length != 64) {
            throw new IllegalStateException("Ed25519 签名长度异常: " + rawSig.length);
        }

        if (sigOutPath.getParent() != null) {
            Files.createDirectories(sigOutPath.getParent());
        }
        String encodedSig = Base64.getEncoder().encodeToString(rawSig);
        Files.writeString(sigOutPath, encodedSig + "\n", StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS);
        System.out.println("SIGNED=" + sigOutPath + " (" + rawSig.length + " bytes)");
    }

    private static void assertDistinctOutput(Path output, Path... inputs) throws IOException {
        if (output == null) return;
        for (Path input : inputs) {
            if (resolvedOutput(output).equals(resolvedOutput(input))
                    || (Files.exists(output) && Files.exists(input) && Files.isSameFile(output, input))) {
                throw new IllegalArgumentException("输出不能与私钥或清单使用同一文件");
            }
        }
    }

    private static Path resolvedOutput(Path path) throws IOException {
        if (Files.exists(path)) return path.toRealPath();
        Path parent = path.getParent();
        return parent == null ? path : resolvedOutput(parent).resolve(path.getFileName());
    }

    private static void handleVerify(String rawPubSpec, Path manifestPath, Path sigPath) throws Exception {
        byte[] rawPub = decodePublicKey32(rawPubSpec);
        PublicKey publicKey = toJdkPublicKey(rawPub);
        byte[] manifestBytes = Files.readAllBytes(manifestPath);
        byte[] rawSig = Base64.getDecoder().decode(Files.readString(sigPath, StandardCharsets.UTF_8).trim());
        if (rawSig.length != 64) {
            throw new IllegalArgumentException("签名解码后不是 64 字节 Ed25519 签名");
        }

        Signature sig = Signature.getInstance("Ed25519");
        sig.initVerify(publicKey);
        sig.update(manifestBytes);
        if (!sig.verify(rawSig)) {
            throw new SecurityException("Ed25519 清单签名校验失败！");
        }
        System.out.println("VERIFY_OK=" + manifestPath);
    }

    private static PrivateKey loadPrivateKey(Path privatePath) throws Exception {
        String text = Files.readString(privatePath, StandardCharsets.UTF_8);
        String body = text
                .replace(PEM_PRIVATE_BEGIN, "")
                .replace(PEM_PRIVATE_END, "")
                .replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "")
                .replaceAll("\\s+", "");
        byte[] der = Base64.getDecoder().decode(body);
        return KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(der));
    }

    private static byte[] extractRawPublicKey(PublicKey publicKey) {
        byte[] x509 = publicKey.getEncoded();
        if (x509.length != 44 || !Arrays.equals(x509, 0, 12, ED25519_X509_PREFIX, 0, 12)) {
            throw new IllegalStateException("非预期的 Ed25519 X.509 公钥编码长度: " + x509.length);
        }
        return Arrays.copyOfRange(x509, 12, 44);
    }

    private static PublicKey toJdkPublicKey(byte[] raw32) throws Exception {
        if (raw32.length != 32) {
            throw new IllegalArgumentException("Ed25519 原始公钥必须为 32 字节");
        }
        byte[] x509 = new byte[44];
        System.arraycopy(ED25519_X509_PREFIX, 0, x509, 0, 12);
        System.arraycopy(raw32, 0, x509, 12, 32);
        return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(x509));
    }

    private static byte[] decodePublicKey32(String spec) {
        String s = spec.trim();
        if (s.matches("^[0-9a-fA-F]{64}$")) {
            return HexFormat.of().parseHex(s);
        }
        byte[] decoded = Base64.getDecoder().decode(s);
        if (decoded.length == 32) {
            return decoded;
        }
        if (decoded.length == 44 && Arrays.equals(decoded, 0, 12, ED25519_X509_PREFIX, 0, 12)) {
            return Arrays.copyOfRange(decoded, 12, 44);
        }
        throw new IllegalArgumentException("无效的 Ed25519 公钥（需 64 位 Hex 或 32 字节 Base64）");
    }

    private static String sha256Hex(Path file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (var in = Files.newInputStream(file)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) {
                md.update(buf, 0, n);
            }
        }
        return HexFormat.of().formatHex(md.digest());
    }

    private static void printUsage() {
        System.err.println("Usage:");
        System.err.println("  java scripts/SignUpdateManifest.java keygen <privateKeyPath> [publicKeyOutPath]");
        System.err.println("  java scripts/SignUpdateManifest.java sign <privateKeyPath> <manifestPath> <sigOutPath>");
        System.err.println("  java scripts/SignUpdateManifest.java verify <publicKeyHexOrBase64> <manifestPath> <sigPath>");
        System.err.println("  java scripts/SignUpdateManifest.java sha256 <filePath>");
    }
}
