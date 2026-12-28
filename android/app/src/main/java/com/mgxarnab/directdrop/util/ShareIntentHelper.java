package com.mgxarnab.directdrop.util;

import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.OpenableColumns;
import com.mgxarnab.directdrop.server.SafDriveManager;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

public final class ShareIntentHelper {
    public static final class ShareResult {
        public final int savedCount;
        public final String savedTextName;
        public final String folderName;

        public ShareResult(int savedCount, String savedTextName, String folderName) {
            this.savedCount = savedCount;
            this.savedTextName = savedTextName;
            this.folderName = folderName;
        }
    }

    private ShareIntentHelper() {}

    public static ShareResult handleShareIntent(Context context, Intent intent) {
        if (intent == null) return null;
        String action = intent.getAction();
        if (!Intent.ACTION_SEND.equals(action) && !Intent.ACTION_SEND_MULTIPLE.equals(action)) return null;

        List<PrefsStore.SharedFolderEntry> roots = PrefsStore.getSharedFolders(context);
        if (roots.isEmpty()) return new ShareResult(0, null, null);
        String primaryName = roots.get(0).name;
        SafDriveManager drive = new SafDriveManager(context);

        if (Intent.ACTION_SEND.equals(action)) {
            Uri streamUri = getParcelableUri(intent);
            if (streamUri != null) {
                boolean ok = copyUri(context, drive, primaryName, streamUri);
                return new ShareResult(ok ? 1 : 0, null, primaryName);
            }
            String text = intent.getStringExtra(Intent.EXTRA_TEXT);
            if (text != null && !text.trim().isEmpty()) {
                SafDriveManager.UploadResult r = drive.savePastedText(primaryName, text);
                return new ShareResult(r.savedName != null ? 1 : 0, r.savedName, primaryName);
            }
            return new ShareResult(0, null, primaryName);
        }

        List<Uri> uris = getParcelableUriList(intent);
        int count = 0;
        for (Uri u : uris) {
            if (copyUri(context, drive, primaryName, u)) count++;
        }
        return new ShareResult(count, null, primaryName);
    }

    private static boolean copyUri(Context context, SafDriveManager drive, String rootName, Uri uri) {
        String name = queryDisplayName(context, uri);
        if (name == null || name.isEmpty()) name = "shared_" + System.currentTimeMillis();
        try (InputStream in = context.getContentResolver().openInputStream(uri)) {
            if (in == null) return false;
            return drive.uploadStream(rootName, name, in, -1L, false).savedName != null;
        } catch (Exception e) {
            return false;
        }
    }

    private static String queryDisplayName(Context context, Uri uri) {
        if ("content".equals(uri.getScheme())) {
            try (Cursor c = context.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst()) return c.getString(0);
            } catch (Exception ignored) {
            }
        }
        String seg = uri.getLastPathSegment();
        if (seg == null) return null;
        int slash = seg.lastIndexOf('/');
        return slash >= 0 ? seg.substring(slash + 1) : seg;
    }

    @SuppressWarnings("deprecation")
    private static Uri getParcelableUri(Intent intent) {
        if (Build.VERSION.SDK_INT >= 33) {
            return intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
        }
        return intent.getParcelableExtra(Intent.EXTRA_STREAM);
    }

    @SuppressWarnings("deprecation")
    private static List<Uri> getParcelableUriList(Intent intent) {
        List<Uri> list = (Build.VERSION.SDK_INT >= 33)
                ? intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri.class)
                : intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
        return list != null ? list : new ArrayList<>();
    }
}
