package com.mgxarnab.directdrop.ui;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Outline;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;
import android.widget.TextView;
import com.mgxarnab.directdrop.BuildConfig;
import com.mgxarnab.directdrop.R;
import com.mgxarnab.directdrop.util.M3Dialog;
import com.mgxarnab.directdrop.util.UiMotion;
import java.io.InputStream;

public final class AboutActivity extends Activity {
    private static final String[] AVATAR_CANDIDATES = {"avatar.png", "avatar.jpg", "avatar.webp"};

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_about);
        UiMotion.setupEdgeToEdge(this, findViewById(R.id.rootAbout));

        View back = findViewById(R.id.btnBack);
        UiMotion.attachPressSpring(back);
        back.setOnClickListener(v -> finish());

        ((TextView) findViewById(R.id.tvVersionPill)).setText("v" + BuildConfig.VERSION_NAME);
        loadLocalAvatar();

        View btnGh = findViewById(R.id.btnGithub);
        UiMotion.attachPressSpring(btnGh);
        btnGh.setOnClickListener(v -> openUrl("https://github.com/MGXARNAB/DirectDrop"));

        findViewById(R.id.rowLicense).setOnClickListener(v -> new M3Dialog(this)
                .setTitle(R.string.about_license_title)
                .setMessage(R.string.about_license_msg)
                .addAction(R.string.about_view_license, M3Dialog.Style.TONAL, d -> {
                    d.dismiss();
                    openUrl("https://www.gnu.org/licenses/gpl-3.0.html");
                })
                .addAction(R.string.close, M3Dialog.Style.OUTLINED, null)
                .show());

        findViewById(R.id.rowCredits).setOnClickListener(v -> new M3Dialog(this)
                .setTitle(R.string.about_credits_title)
                .setMessage(R.string.about_credits_msg)
                .addAction(R.string.about_open_localsend, M3Dialog.Style.TONAL, d -> {
                    d.dismiss();
                    openUrl("https://github.com/localsend/localsend");
                })
                .addAction(R.string.about_open_spotcast, M3Dialog.Style.TONAL, d -> {
                    d.dismiss();
                    openUrl("https://github.com/Cyberkillert/SpotCast");
                })
                .addAction(R.string.about_open_transfer, M3Dialog.Style.TONAL, d -> {
                    d.dismiss();
                    openUrl("https://github.com/matan-h/Transfer");
                })
                .addAction(R.string.close, M3Dialog.Style.OUTLINED, null)
                .show());
    }

    private void loadLocalAvatar() {
        View frame = findViewById(R.id.avatarFrame);
        ImageView iv = findViewById(R.id.ivDevAvatar);
        View fallback = findViewById(R.id.tvDevAvatarFallback);
        if (frame == null || iv == null) return;

        final float radiusPx = 16f * getResources().getDisplayMetrics().density;
        frame.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radiusPx);
            }
        });
        frame.setClipToOutline(true);

        Bitmap bmp = null;
        for (String assetName : AVATAR_CANDIDATES) {
            try (InputStream is = getAssets().open(assetName)) {
                bmp = BitmapFactory.decodeStream(is);
                if (bmp != null) break;
            } catch (Exception ignored) {}
        }
        if (bmp != null) {
            iv.setImageBitmap(bmp);
            iv.setVisibility(View.VISIBLE);
            if (fallback != null) fallback.setVisibility(View.GONE);
        }
    }

    private void openUrl(String url) {
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
        catch (Exception ignored) {}
    }
}
