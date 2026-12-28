package com.mgxarnab.directdrop.util;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public final class FileOpener {
    private static final Map<String, String> EXT_MIME = new HashMap<>();

    static {
        EXT_MIME.put("apk", "application/vnd.android.package-archive");
        EXT_MIME.put("3gp", "video/3gpp");
        EXT_MIME.put("avi", "video/x-msvideo");
        EXT_MIME.put("mkv", "video/x-matroska");
        EXT_MIME.put("mov", "video/quicktime");
        EXT_MIME.put("mp4", "video/mp4");
        EXT_MIME.put("m4v", "video/mp4");
        EXT_MIME.put("webm", "video/webm");
        EXT_MIME.put("mp3", "audio/mpeg");
        EXT_MIME.put("m4a", "audio/mp4");
        EXT_MIME.put("aac", "audio/aac");
        EXT_MIME.put("flac", "audio/flac");
        EXT_MIME.put("ogg", "audio/ogg");
        EXT_MIME.put("opus", "audio/opus");
        EXT_MIME.put("wav", "audio/wav");
        EXT_MIME.put("jpg", "image/jpeg");
        EXT_MIME.put("jpeg", "image/jpeg");
        EXT_MIME.put("png", "image/png");
        EXT_MIME.put("gif", "image/gif");
        EXT_MIME.put("webp", "image/webp");
        EXT_MIME.put("bmp", "image/bmp");
        EXT_MIME.put("heic", "image/heic");
        EXT_MIME.put("pdf", "application/pdf");
        EXT_MIME.put("zip", "application/zip");
        EXT_MIME.put("rar", "application/vnd.rar");
        EXT_MIME.put("7z", "application/x-7z-compressed");
        EXT_MIME.put("tar", "application/x-tar");
        EXT_MIME.put("gz", "application/gzip");
        EXT_MIME.put("doc", "application/msword");
        EXT_MIME.put("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document");
        EXT_MIME.put("xls", "application/vnd.ms-excel");
        EXT_MIME.put("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        EXT_MIME.put("ppt", "application/vnd.ms-powerpoint");
        EXT_MIME.put("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation");
        EXT_MIME.put("txt", "text/plain");
        EXT_MIME.put("md", "text/plain");
        EXT_MIME.put("log", "text/plain");
        EXT_MIME.put("conf", "text/plain");
        EXT_MIME.put("cfg", "text/plain");
        EXT_MIME.put("ini", "text/plain");
        EXT_MIME.put("sh", "text/plain");
        EXT_MIME.put("py", "text/plain");
        EXT_MIME.put("java", "text/plain");
        EXT_MIME.put("kt", "text/plain");
        EXT_MIME.put("c", "text/plain");
        EXT_MIME.put("cpp", "text/plain");
        EXT_MIME.put("h", "text/plain");
        EXT_MIME.put("js", "text/plain");
        EXT_MIME.put("css", "text/plain");
        EXT_MIME.put("json", "text/plain");
        EXT_MIME.put("xml", "text/plain");
        EXT_MIME.put("csv", "text/csv");
        EXT_MIME.put("html", "text/html");
        EXT_MIME.put("htm", "text/html");
        EXT_MIME.put("torrent", "application/x-bittorrent");
    }

    private FileOpener() {}

    public static String inferMime(Context ctx, Uri uri, String fileName, String fallbackMime) {
        if (DocumentsContract.isTreeUri(uri) && !DocumentsContract.isDocumentUri(ctx, uri)) {
            return DocumentsContract.Document.MIME_TYPE_DIR;
        }
        String ext = SecurityUtils.getExtension(fileName != null ? fileName : uri.toString());
        String byExt = EXT_MIME.get(ext.toLowerCase(Locale.ROOT));
        if (byExt != null) return byExt;
        try {
            String providerType = ctx.getContentResolver().getType(uri);
            if (providerType != null && !providerType.isEmpty() && !"application/octet-stream".equals(providerType)) {
                return providerType;
            }
        } catch (Exception ignored) {
        }
        if (fallbackMime != null && !fallbackMime.isEmpty() && !"application/octet-stream".equals(fallbackMime)) {
            return fallbackMime;
        }
        return "*/*";
    }

    public static boolean openUri(Context ctx, Uri uri, String fileName, String fallbackMime, String chooserTitle) {
        if (uri == null || "file".equalsIgnoreCase(uri.getScheme())) return false;
        try {
            String type = inferMime(ctx, uri, fileName, fallbackMime);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, type);
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            ctx.startActivity(Intent.createChooser(intent, chooserTitle));
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
