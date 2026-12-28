package com.mgxarnab.directdrop.util;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

public final class PreviewSupport {
    public enum Type { IMAGE, VIDEO, AUDIO, PDF, TEXT, NONE }

    private static final Set<String> IMAGE_EXTS = new HashSet<>(Arrays.asList(
            "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif"
    ));

    private static final Set<String> VIDEO_EXTS = new HashSet<>(Arrays.asList(
            "mp4", "m4v", "webm", "3gp", "mkv", "mov"
    ));

    private static final Set<String> AUDIO_EXTS = new HashSet<>(Arrays.asList(
            "mp3", "m4a", "aac", "wav", "flac", "ogg", "oga", "opus"
    ));

    private static final Set<String> TEXT_EXTS = new HashSet<>(Arrays.asList(
            "txt", "md", "markdown", "json", "csv", "log", "py", "java", "kt", "kts",
            "js", "mjs", "cjs", "jsx", "tsx", "css", "html", "htm", "xml", "svg",
            "sh", "bash", "zsh", "conf", "cfg", "ini", "yaml", "yml", "toml",
            "c", "cpp", "cc", "h", "hpp", "rs", "go", "gradle", "properties", "sql", "env"
    ));

    private PreviewSupport() {}

    public static Type classify(String fileName, String mime) {
        String ext = SecurityUtils.getExtension(fileName).toLowerCase(Locale.ROOT);
        if (IMAGE_EXTS.contains(ext)) return Type.IMAGE;
        if (VIDEO_EXTS.contains(ext)) return Type.VIDEO;
        if (AUDIO_EXTS.contains(ext)) return Type.AUDIO;
        if ("pdf".equals(ext)) return Type.PDF;
        if (TEXT_EXTS.contains(ext)) return Type.TEXT;

        String m = mime != null ? mime.toLowerCase(Locale.ROOT) : "";
        if (m.startsWith("image/") && !m.contains("svg")) return Type.IMAGE;
        if (m.startsWith("video/")) return Type.VIDEO;
        if (m.startsWith("audio/")) return Type.AUDIO;
        if ("application/pdf".equals(m)) return Type.PDF;
        if (m.startsWith("text/") || "application/json".equals(m)) return Type.TEXT;
        return Type.NONE;
    }

    public static boolean isPreviewable(String fileName, String mime) {
        return classify(fileName, mime) != Type.NONE;
    }

    public static String labelFor(Type type) {
        switch (type) {
            case IMAGE: return "Photo";
            case VIDEO: return "Video";
            case AUDIO: return "Audio";
            case PDF: return "PDF";
            case TEXT: return "Text";
            default: return "File";
        }
    }
}
