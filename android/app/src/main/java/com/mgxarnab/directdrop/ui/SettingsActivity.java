package com.mgxarnab.directdrop.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import com.mgxarnab.directdrop.R;
import com.mgxarnab.directdrop.server.DirectDropService;
import com.mgxarnab.directdrop.util.M3Dialog;
import com.mgxarnab.directdrop.util.PrefsStore;
import com.mgxarnab.directdrop.util.UiMotion;

public final class SettingsActivity extends Activity {
    private static final int REQ_PICK_SAVE_FOLDER = 201;

    private TextView tvAliasSummary, tvQuickSaveSummary, tvSaveFolderSummary, tvPinSummary, tvPasswordSummary, tvBatterySummary;
    private TextView tvIpConfigSummary, tvPortSummary, tvTimeoutSummary, tvMulticastSummary;
    private Switch switchAnimations, switchSaveGallery, switchHistory, switchReadOnly, switchIpApprove, switchAdvanced;
    private View sectionAdvanced;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        UiMotion.setupEdgeToEdge(this, findViewById(R.id.rootSettings));

        View back = findViewById(R.id.btnBack);
        UiMotion.attachPressSpring(back);
        back.setOnClickListener(v -> finish());

        tvAliasSummary = findViewById(R.id.tvAliasSummary);
        tvQuickSaveSummary = findViewById(R.id.tvQuickSaveSummary);
        tvSaveFolderSummary = findViewById(R.id.tvSaveFolderSummary);
        tvPinSummary = findViewById(R.id.tvPinSummary);
        tvPasswordSummary = findViewById(R.id.tvPasswordSummary);
        tvBatterySummary = findViewById(R.id.tvBatterySummary);

        tvIpConfigSummary = findViewById(R.id.tvIpConfigSummary);
        tvPortSummary = findViewById(R.id.tvPortSummary);
        tvTimeoutSummary = findViewById(R.id.tvTimeoutSummary);
        tvMulticastSummary = findViewById(R.id.tvMulticastSummary);
        sectionAdvanced = findViewById(R.id.sectionAdvanced);

        switchAnimations = findViewById(R.id.switchAnimations);
        switchSaveGallery = findViewById(R.id.switchSaveGallery);
        switchHistory = findViewById(R.id.switchHistory);
        switchReadOnly = findViewById(R.id.switchReadOnly);
        switchIpApprove = findViewById(R.id.switchIpApprove);
        switchAdvanced = findViewById(R.id.switchAdvanced);

        switchAnimations.setChecked(PrefsStore.isAnimationsEnabled(this));
        switchAnimations.setOnCheckedChangeListener((b, checked) -> { PrefsStore.setAnimationsEnabled(this, checked); UiMotion.invalidateMotionCache(); });
        findViewById(R.id.rowAnimations).setOnClickListener(v -> switchAnimations.toggle());

        switchSaveGallery.setChecked(PrefsStore.isSaveToGalleryEnabled(this));
        switchSaveGallery.setOnCheckedChangeListener((b, checked) -> PrefsStore.setSaveToGalleryEnabled(this, checked));
        findViewById(R.id.rowSaveGallery).setOnClickListener(v -> switchSaveGallery.toggle());

        switchHistory.setChecked(PrefsStore.isSaveHistoryEnabled(this));
        switchHistory.setOnCheckedChangeListener((b, checked) -> PrefsStore.setSaveHistoryEnabled(this, checked));
        findViewById(R.id.rowHistory).setOnClickListener(v -> switchHistory.toggle());

        switchReadOnly.setChecked(PrefsStore.isReadOnly(this));
        switchReadOnly.setOnCheckedChangeListener((b, checked) -> PrefsStore.setReadOnly(this, checked));
        findViewById(R.id.rowReadOnly).setOnClickListener(v -> switchReadOnly.toggle());

        switchIpApprove.setChecked(PrefsStore.isIpApproveEnabled(this));
        switchIpApprove.setOnCheckedChangeListener((b, checked) -> PrefsStore.setIpApproveEnabled(this, checked));
        findViewById(R.id.rowIpApprove).setOnClickListener(v -> switchIpApprove.toggle());

        boolean advOn = PrefsStore.isAdvancedEnabled(this);
        switchAdvanced.setChecked(advOn);
        sectionAdvanced.setVisibility(advOn ? View.VISIBLE : View.GONE);
        switchAdvanced.setOnCheckedChangeListener((b, checked) -> {
            PrefsStore.setAdvancedEnabled(this, checked);
            sectionAdvanced.setVisibility(checked ? View.VISIBLE : View.GONE);
            refreshSummaries();
        });
        findViewById(R.id.rowAdvancedToggle).setOnClickListener(v -> switchAdvanced.toggle());

        findViewById(R.id.rowAlias).setOnClickListener(v -> showAliasDialog());
        findViewById(R.id.rowQuickSave).setOnClickListener(v -> showQuickSaveDialog());
        findViewById(R.id.rowSaveFolder).setOnClickListener(v -> showSaveFolderDialog());
        findViewById(R.id.rowReceivePin).setOnClickListener(v -> showPinDialog());
        findViewById(R.id.rowPassword).setOnClickListener(v -> showPasswordDialog());
        findViewById(R.id.rowBattery).setOnClickListener(v -> requestBatteryExemption());

        // Advanced rows (only visible after enabling Advanced settings)
        findViewById(R.id.rowIpConfig).setOnClickListener(v -> showIpConfigDialog());
        findViewById(R.id.rowPort).setOnClickListener(v -> showPortDialog());
        findViewById(R.id.rowDiscoveryTimeout).setOnClickListener(v -> showTimeoutDialog());
        findViewById(R.id.rowMulticast).setOnClickListener(v -> showMulticastDialog());
        findViewById(R.id.rowRestartServer).setOnClickListener(v -> restartServer());

        refreshSummaries();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshSummaries();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_SAVE_FOLDER && resultCode == RESULT_OK && data != null && data.getData() != null) {
            if (PrefsStore.setSaveFolderUri(this, data.getData())) {
                refreshSummaries();
                Toast.makeText(this, "Save folder updated", Toast.LENGTH_SHORT).show();
            } else {
                Toast.makeText(this, "Could not access selected folder", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void refreshSummaries() {
        tvAliasSummary.setText(PrefsStore.getDeviceAlias(this));

        String qs = PrefsStore.getQuickSaveMode(this);
        if (PrefsStore.QUICK_SAVE_TRUSTED.equals(qs)) tvQuickSaveSummary.setText(R.string.setting_quicksave_trusted);
        else if (PrefsStore.QUICK_SAVE_ALL.equals(qs)) tvQuickSaveSummary.setText(R.string.setting_quicksave_all);
        else tvQuickSaveSummary.setText(R.string.setting_quicksave_off);

        String saveLbl = PrefsStore.getSaveFolderLabel(this);
        tvSaveFolderSummary.setText(saveLbl != null ? saveLbl : getString(R.string.setting_save_folder_default));

        tvPinSummary.setText(PrefsStore.hasReceivePin(this) ? R.string.setting_pin_on : R.string.setting_pin_off);
        tvPasswordSummary.setText(PrefsStore.hasDrivePassword(this) ? R.string.setting_password_on : R.string.setting_password_off);

        PowerManager pm = getSystemService(PowerManager.class);
        boolean exempt = pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        tvBatterySummary.setText(exempt ? R.string.setting_battery_already : R.string.setting_battery_summary);

        String ipFilter = PrefsStore.getRawIpFilter(this);
        tvIpConfigSummary.setText(ipFilter.isEmpty() ? getString(R.string.setting_ip_config_all) : ipFilter);
        tvPortSummary.setText(getString(R.string.setting_port_summary, PrefsStore.getPort(this)));
        tvTimeoutSummary.setText(getString(R.string.setting_timeout_summary, PrefsStore.getDiscoveryTimeoutMs(this)));
        tvMulticastSummary.setText(PrefsStore.getMulticastGroup(this));
    }

    private void showSaveFolderDialog() {
        M3Dialog dlg = new M3Dialog(this)
                .setTitle(R.string.setting_save_folder_title)
                .setMessage("Choose where incoming files are saved.");
        if (PrefsStore.getSaveFolderUri(this) != null) {
            dlg.addAction(R.string.setting_save_folder_reset, M3Dialog.Style.OUTLINED, d -> {
                PrefsStore.setSaveFolderUri(this, null);
                refreshSummaries();
                d.dismiss();
            });
        }
        dlg.addAction(R.string.cancel, M3Dialog.Style.OUTLINED, null)
                .addAction("Choose folder", M3Dialog.Style.FILLED, d -> {
                    d.dismiss();
                    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                            | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                    startActivityForResult(intent, REQ_PICK_SAVE_FOLDER);
                })
                .show();
    }

    private void showPinDialog() {
        View view = getLayoutInflater().inflate(R.layout.dialog_input, null);
        EditText input = view.findViewById(R.id.etDialogInput);
        input.setHint(R.string.setting_pin_hint);
        input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);

        M3Dialog dlg = new M3Dialog(this)
                .setTitle(R.string.setting_pin_title)
                .setView(view);
        if (PrefsStore.hasReceivePin(this)) {
            dlg.addAction(R.string.remove, M3Dialog.Style.ERROR, d -> {
                PrefsStore.setReceivePin(this, "");
                refreshSummaries();
                Toast.makeText(this, R.string.setting_pin_cleared, Toast.LENGTH_SHORT).show();
                d.dismiss();
            });
        }
        dlg.addAction(R.string.cancel, M3Dialog.Style.OUTLINED, null)
                .addAction(R.string.save, M3Dialog.Style.FILLED, d -> {
                    String raw = input.getText() != null ? input.getText().toString().trim() : "";
                    if (!raw.isEmpty() && (raw.length() < 4 || raw.length() > 12)) {
                        Toast.makeText(this, "PIN must be 4–12 digits", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    PrefsStore.setReceivePin(this, raw);
                    refreshSummaries();
                    Toast.makeText(this, raw.isEmpty() ? R.string.setting_pin_cleared : R.string.setting_pin_saved, Toast.LENGTH_SHORT).show();
                    d.dismiss();
                })
                .show();
    }

    private void showIpConfigDialog() {
        View view = getLayoutInflater().inflate(R.layout.dialog_input, null);
        EditText input = view.findViewById(R.id.etDialogInput);
        input.setHint(R.string.setting_ip_config_hint);
        input.setText(PrefsStore.getRawIpFilter(this));

        M3Dialog dlg = new M3Dialog(this)
                .setTitle(R.string.setting_ip_config_title)
                .setMessage(R.string.setting_ip_config_msg)
                .setView(view);
        if (!PrefsStore.getRawIpFilter(this).isEmpty()) {
            dlg.addAction("Reset", M3Dialog.Style.OUTLINED, d -> {
                PrefsStore.setIpFilter(this, "");
                refreshSummaries();
                d.dismiss();
            });
        }
        dlg.addAction(R.string.cancel, M3Dialog.Style.OUTLINED, null)
                .addAction(R.string.save, M3Dialog.Style.FILLED, d -> {
                    PrefsStore.setIpFilter(this, input.getText() != null ? input.getText().toString() : "");
                    refreshSummaries();
                    d.dismiss();
                })
                .show();
    }

    private void showTimeoutDialog() {
        View view = getLayoutInflater().inflate(R.layout.dialog_input, null);
        EditText input = view.findViewById(R.id.etDialogInput);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setText(String.valueOf(PrefsStore.getDiscoveryTimeoutMs(this)));

        new M3Dialog(this)
                .setTitle(R.string.setting_timeout_title)
                .setMessage("Per-host timeout in milliseconds (200–3000).")
                .setView(view)
                .addAction(R.string.cancel, M3Dialog.Style.OUTLINED, null)
                .addAction(R.string.save, M3Dialog.Style.FILLED, d -> {
                    try {
                        int ms = Integer.parseInt(input.getText().toString().trim());
                        if (ms < 200 || ms > 3000) throw new NumberFormatException();
                        PrefsStore.setDiscoveryTimeoutMs(this, ms);
                        refreshSummaries();
                        d.dismiss();
                    } catch (NumberFormatException e) {
                        Toast.makeText(this, "Enter a value between 200 and 3000 ms", Toast.LENGTH_SHORT).show();
                    }
                })
                .show();
    }

    private void showMulticastDialog() {
        View view = getLayoutInflater().inflate(R.layout.dialog_input, null);
        EditText input = view.findViewById(R.id.etDialogInput);
        input.setText(PrefsStore.getMulticastGroup(this));

        new M3Dialog(this)
                .setTitle(R.string.setting_multicast_title)
                .setMessage("IPv4 multicast group (224.0.0.0–239.255.255.255). Default: 224.0.0.167")
                .setView(view)
                .addAction("Default", M3Dialog.Style.OUTLINED, d -> {
                    PrefsStore.setMulticastGroup(this, PrefsStore.DEFAULT_MULTICAST_GROUP);
                    refreshSummaries();
                    d.dismiss();
                })
                .addAction(R.string.save, M3Dialog.Style.FILLED, d -> {
                    String addr = input.getText() != null ? input.getText().toString().trim() : "";
                    if (!PrefsStore.setMulticastGroup(this, addr)) {
                        Toast.makeText(this, "Invalid IPv4 multicast address", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    refreshSummaries();
                    d.dismiss();
                })
                .show();
    }

    private void restartServer() {
        Intent i = new Intent(this, DirectDropService.class).setAction(DirectDropService.ACTION_RESTART);
        try { startForegroundService(i); }
        catch (Exception e) { try { startService(i); } catch (Exception ignored) {} }
        Toast.makeText(this, R.string.server_restarting, Toast.LENGTH_SHORT).show();
    }

    private void showQuickSaveDialog() {
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        float dp = getResources().getDisplayMetrics().density;
        String current = PrefsStore.getQuickSaveMode(this);

        final String[] modes = {PrefsStore.QUICK_SAVE_OFF, PrefsStore.QUICK_SAVE_TRUSTED, PrefsStore.QUICK_SAVE_ALL};
        final int[] labels = {R.string.setting_quicksave_off, R.string.setting_quicksave_trusted, R.string.setting_quicksave_all};

        final Dialog shown = new M3Dialog(this)
                .setTitle(R.string.setting_quicksave_title)
                .setView(body)
                .addAction(R.string.close, M3Dialog.Style.OUTLINED, null)
                .show();
        if (shown == null) return;

        for (int i = 0; i < modes.length; i++) {
            final String mode = modes[i];
            boolean selected = mode.equals(current);
            Button btn = new Button(this);
            btn.setText(labels[i]);
            btn.setAllCaps(false);
            btn.setTextSize(13.5f);
            btn.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
            btn.setStateListAnimator(null);
            btn.setBackgroundResource(selected ? R.drawable.bg_m3_btn_filled : R.drawable.bg_m3_btn_tonal);
            btn.setTextColor(getColor(selected ? R.color.m3_on_primary : R.color.m3_on_secondary_container));
            int pad = Math.round(14f * dp);
            btn.setPadding(pad, 0, pad, 0);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Math.round(46f * dp));
            if (i > 0) lp.topMargin = Math.round(8f * dp);
            btn.setLayoutParams(lp);
            UiMotion.attachPressSpring(btn);
            btn.setOnClickListener(v -> {
                PrefsStore.setQuickSaveMode(this, mode);
                refreshSummaries();
                shown.dismiss();
            });
            body.addView(btn);
        }
    }

    private void showAliasDialog() {
        View view = getLayoutInflater().inflate(R.layout.dialog_input, null);
        EditText input = view.findViewById(R.id.etDialogInput);
        input.setHint(R.string.setting_alias_hint);
        input.setText(PrefsStore.getDeviceAlias(this));
        input.setSelection(input.getText().length());

        new M3Dialog(this)
                .setTitle(R.string.setting_alias_title)
                .setView(view)
                .addAction(R.string.cancel, M3Dialog.Style.OUTLINED, null)
                .addAction(R.string.save, M3Dialog.Style.FILLED, d -> {
                    PrefsStore.setDeviceAlias(this, input.getText() != null ? input.getText().toString() : "");
                    refreshSummaries();
                    d.dismiss();
                })
                .show();
    }

    private void showPortDialog() {
        View view = getLayoutInflater().inflate(R.layout.dialog_input, null);
        EditText input = view.findViewById(R.id.etDialogInput);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setText(String.valueOf(PrefsStore.getPort(this)));

        new M3Dialog(this)
                .setTitle(R.string.setting_port_title)
                .setView(view)
                .addAction(R.string.cancel, M3Dialog.Style.OUTLINED, null)
                .addAction(R.string.save, M3Dialog.Style.FILLED, d -> {
                    try {
                        int port = Integer.parseInt(input.getText().toString().trim());
                        if (port < 1024 || port > 65535) throw new NumberFormatException();
                        PrefsStore.setPort(this, port);
                        refreshSummaries();
                        d.dismiss();
                    } catch (NumberFormatException e) {
                        Toast.makeText(this, R.string.invalid_port, Toast.LENGTH_SHORT).show();
                    }
                })
                .show();
    }

    private void showPasswordDialog() {
        View view = getLayoutInflater().inflate(R.layout.dialog_input, null);
        EditText input = view.findViewById(R.id.etDialogInput);
        input.setHint(R.string.setting_password_hint);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);

        M3Dialog dlg = new M3Dialog(this)
                .setTitle(R.string.setting_password_title)
                .setView(view);

        if (PrefsStore.hasDrivePassword(this)) {
            dlg.addAction(R.string.remove, M3Dialog.Style.ERROR, d -> {
                PrefsStore.setDrivePassword(this, "");
                refreshSummaries();
                Toast.makeText(this, R.string.setting_password_cleared, Toast.LENGTH_SHORT).show();
                d.dismiss();
            });
        }
        dlg.addAction(R.string.cancel, M3Dialog.Style.OUTLINED, null)
                .addAction(R.string.save, M3Dialog.Style.FILLED, d -> {
                    String raw = input.getText() != null ? input.getText().toString() : "";
                    PrefsStore.setDrivePassword(this, raw);
                    refreshSummaries();
                    Toast.makeText(this, raw.isEmpty() ? R.string.setting_password_cleared : R.string.setting_password_saved, Toast.LENGTH_SHORT).show();
                    d.dismiss();
                })
                .show();
    }

    private void requestBatteryExemption() {
        PowerManager pm = getSystemService(PowerManager.class);
        if (pm != null && pm.isIgnoringBatteryOptimizations(getPackageName())) {
            Toast.makeText(this, R.string.setting_battery_already, Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            try { startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); } catch (Exception ignored) {}
        }
    }
}
