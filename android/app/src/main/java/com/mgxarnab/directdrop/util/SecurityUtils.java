package com.mgxarnab.directdrop.util;

import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

public final class SecurityUtils {
    private static final SecureRandom RNG = new SecureRandom();
    private static final Pattern WIN_RESERVED = Pattern.compile("^(con|prn|aux|nul|com[1-9]|lpt[1-9])(\\.|$)", Pattern.CASE_INSENSITIVE);
    private static final Pattern ANDROID_MODEL = Pattern.compile("Android[^;)]*;\\s*([^;)]+)", Pattern.CASE_INSENSITIVE);
    private static final int PBKDF2_ITERATIONS = 120_000;
    private static final int PBKDF2_KEY_BITS = 256;

    public static final Set<String> ALREADY_COMPRESSED_EXTS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "zip", "rar", "7z", "gz", "xz", "bz2", "zst", "apk", "jar",
            "jpg", "jpeg", "png", "gif", "webp", "heic", "heif", "avif",
            "mp3", "m4a", "aac", "ogg", "oga", "opus", "flac", "wma",
            "mp4", "m4v", "mkv", "mov", "webm", "avi", "3gp", "wmv", "pdf"
    )));

    public static final Set<String> ACTIVE_CONTENT_EXTS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
            "svg", "svgz", "html", "htm", "xhtml", "xml", "js", "mjs"
    )));

    private static final Set<String> ARCHIVE_EXTS = new HashSet<>(Arrays.asList(
            "zip", "rar", "7z", "tar", "gz", "xz", "bz2", "apk"
    ));

    private static final Set<String> DOC_EXTS = new HashSet<>(Arrays.asList(
            "pdf", "txt", "md", "json", "csv", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "log", "py", "css", "kt", "java"
    ));

    private static final Map<String, String> MEDIA_MIME_MAP = new HashMap<>();

    static {
        MEDIA_MIME_MAP.put("mp4", "video/mp4");
        MEDIA_MIME_MAP.put("m4v", "video/mp4");
        MEDIA_MIME_MAP.put("webm", "video/webm");
        MEDIA_MIME_MAP.put("ogv", "video/ogg");
        MEDIA_MIME_MAP.put("mov", "video/quicktime");
        MEDIA_MIME_MAP.put("mkv", "video/x-matroska");
        MEDIA_MIME_MAP.put("avi", "video/x-msvideo");
        MEDIA_MIME_MAP.put("3gp", "video/3gpp");
        MEDIA_MIME_MAP.put("wmv", "video/x-ms-wmv");
        MEDIA_MIME_MAP.put("mpeg", "video/mpeg");
        MEDIA_MIME_MAP.put("mpg", "video/mpeg");
        MEDIA_MIME_MAP.put("ts", "video/mp2t");
        MEDIA_MIME_MAP.put("flv", "video/x-flv");
        MEDIA_MIME_MAP.put("mp3", "audio/mpeg");
        MEDIA_MIME_MAP.put("m4a", "audio/mp4");
        MEDIA_MIME_MAP.put("aac", "audio/aac");
        MEDIA_MIME_MAP.put("wav", "audio/wav");
        MEDIA_MIME_MAP.put("flac", "audio/flac");
        MEDIA_MIME_MAP.put("ogg", "audio/ogg");
        MEDIA_MIME_MAP.put("oga", "audio/ogg");
        MEDIA_MIME_MAP.put("opus", "audio/opus");
        MEDIA_MIME_MAP.put("jpg", "image/jpeg");
        MEDIA_MIME_MAP.put("jpeg", "image/jpeg");
        MEDIA_MIME_MAP.put("png", "image/png");
        MEDIA_MIME_MAP.put("gif", "image/gif");
        MEDIA_MIME_MAP.put("webp", "image/webp");
        MEDIA_MIME_MAP.put("avif", "image/avif");
        MEDIA_MIME_MAP.put("bmp", "image/bmp");
        MEDIA_MIME_MAP.put("ico", "image/x-icon");
        MEDIA_MIME_MAP.put("pdf", "application/pdf");
        MEDIA_MIME_MAP.put("txt", "text/plain; charset=utf-8");
        MEDIA_MIME_MAP.put("md", "text/plain; charset=utf-8");
        MEDIA_MIME_MAP.put("json", "application/json");
        MEDIA_MIME_MAP.put("csv", "text/csv");
        MEDIA_MIME_MAP.put("zip", "application/zip");
    }

    private SecurityUtils() {}

    public static String randomToken(int byteCount) {
        byte[] bytes = new byte[byteCount];
        RNG.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static String hashPassword(String password) {
        byte[] salt = new byte[16];
        RNG.nextBytes(salt);
        byte[] derived = derivePbkdf2(password, salt, PBKDF2_ITERATIONS);
        Base64.Encoder enc = Base64.getUrlEncoder().withoutPadding();
        return "pbkdf2$" + PBKDF2_ITERATIONS + "$" + enc.encodeToString(salt) + "$" + enc.encodeToString(derived);
    }

    public static boolean verifyPassword(String storedHash, String candidate) {
        if (storedHash == null || storedHash.trim().isEmpty()) return true;
        if (candidate == null) return false;
        String[] parts = storedHash.split("\\$");
        if (parts.length != 4 || !"pbkdf2".equals(parts[0])) return false;
        try {
            int iterations = Integer.parseInt(parts[1]);
            Base64.Decoder dec = Base64.getUrlDecoder();
            byte[] salt = dec.decode(parts[2]);
            byte[] expected = dec.decode(parts[3]);
            byte[] actual = derivePbkdf2(candidate, salt, iterations);
            return MessageDigest.isEqual(expected, actual);
        } catch (Exception e) {
            return false;
        }
    }

    private static byte[] derivePbkdf2(String password, byte[] salt, int iterations) {
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, iterations, PBKDF2_KEY_BITS);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException("PBKDF2 unavailable", e);
        } finally {
            spec.clearPassword();
        }
    }

    public static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        return MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    public static String sanitizeFilename(String rawName) {
        String s = (rawName == null ? "file" : rawName).replace('\\', '/');
        int slash = s.lastIndexOf('/');
        String base = slash >= 0 ? s.substring(slash + 1) : s;
        StringBuilder sb = new StringBuilder(base.length());
        for (int i = 0; i < base.length(); i++) {
            char c = base.charAt(i);
            if (c < 0x20 || c == 0x7F || "\"<>|:*?".indexOf(c) >= 0) sb.append('_');
            else sb.append(c);
        }
        String clean = sb.toString().trim();
        while (clean.startsWith(".")) clean = clean.substring(1);
        while (clean.endsWith(".") || clean.endsWith(" ")) clean = clean.substring(0, clean.length() - 1);
        if (clean.isEmpty() || ".".equals(clean) || "..".equals(clean)) clean = "file";
        if (WIN_RESERVED.matcher(clean).find()) clean = "_" + clean;
        if (clean.length() > 180) {
            int dot = clean.lastIndexOf('.');
            String ext = (dot > 0 && clean.length() - dot <= 16) ? clean.substring(dot) : "";
            clean = clean.substring(0, 180 - ext.length()) + ext;
        }
        return clean;
    }

    public static String sanitizeText(String raw, int maxLen, String fallback) {
        if (raw == null) return fallback;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length() && sb.length() < maxLen; i++) {
            char c = raw.charAt(i);
            if (c >= 0x20 && c != 0x7F) sb.append(c);
        }
        String clean = sb.toString().trim();
        return clean.isEmpty() ? fallback : clean;
    }

    public static String sanitizeId(String raw, int maxLen) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length() && sb.length() < maxLen; i++) {
            char c = raw.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || c == '-') {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    public static String normalizeIp(String rawIp) {
        if (rawIp == null) return "";
        String t = rawIp.trim();
        if (t.startsWith("[") && t.endsWith("]")) t = t.substring(1, t.length() - 1);
        if (t.toLowerCase(Locale.ROOT).startsWith("::ffff:")) t = t.substring(7);
        return t;
    }

    public static boolean isLoopbackIp(String rawIp) {
        String ip = normalizeIp(rawIp);
        if ("127.0.0.1".equals(ip) || "::1".equals(ip) || "localhost".equalsIgnoreCase(ip)) return true;
        try {
            return InetAddress.getByName(ip).isLoopbackAddress();
        } catch (Exception e) {
            return false;
        }
    }


    public static boolean isNonLanIp(String rawIp) {
        String ip = normalizeIp(rawIp);
        if (ip.isEmpty() || isLoopbackIp(ip)) return true;
        return ip.startsWith("192.0.0.") || ip.startsWith("169.254.") || ip.startsWith("127.");
    }

    public static String getExtension(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        return (dot >= 0 && dot < name.length() - 1) ? name.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
    }

    public static String[] classifyFileKind(String name, boolean isDir, String fallbackMime) {
        if (isDir) return new String[]{"folder", "inode/directory"};
        String ext = getExtension(name);
        if (ACTIVE_CONTENT_EXTS.contains(ext)) return new String[]{"doc", "application/octet-stream"};
        String mime = MEDIA_MIME_MAP.get(ext);
        if (mime == null) {
            mime = (fallbackMime != null && !fallbackMime.trim().isEmpty()) ? fallbackMime : "application/octet-stream";
        }
        String lowerMime = mime.toLowerCase(Locale.ROOT);
        if (lowerMime.startsWith("video/")) return new String[]{"video", mime};
        if (lowerMime.startsWith("audio/")) return new String[]{"audio", mime};
        if (lowerMime.startsWith("image/")) return new String[]{"image", mime};
        if (ARCHIVE_EXTS.contains(ext)) return new String[]{"archive", mime};
        if (DOC_EXTS.contains(ext)) return new String[]{"doc", mime};
        return new String[]{"file", mime};
    }

    public static String friendlyUserAgentName(String ua) {
        if (ua == null || ua.trim().isEmpty()) return "Unknown device";
        String low = ua.toLowerCase(Locale.ROOT);
        if (low.contains("curl")) return "CLI (curl)";
        if (low.contains("android")) {
            Matcher m = ANDROID_MODEL.matcher(ua);
            if (m.find()) {
                String model = m.group(1).trim();
                int bIdx = model.indexOf(" Build/");
                if (bIdx > 0) model = model.substring(0, bIdx).trim();
                if (!model.isEmpty() && !"k".equalsIgnoreCase(model)) return model;
            }
            return "Android device";
        }
        if (low.contains("iphone")) return "iPhone";
        if (low.contains("ipad")) return "iPad";
        if (low.contains("windows")) return "Windows PC";
        if (low.contains("macintosh") || low.contains("mac os")) return "Mac";
        if (low.contains("linux")) return "Linux device";
        return "LAN device";
    }

    public static String sha256Hex(byte[] bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) sb.append(String.format(Locale.ROOT, "%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return Integer.toHexString(Arrays.hashCode(bytes));
        }
    }
}
