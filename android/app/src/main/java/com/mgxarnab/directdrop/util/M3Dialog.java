package com.mgxarnab.directdrop.util;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.mgxarnab.directdrop.R;
import java.util.ArrayList;
import java.util.List;

public final class M3Dialog {
    public enum Style { FILLED, TONAL, OUTLINED, ERROR }

    public interface ActionClick {
        void onClick(Dialog dialog);
    }

    private static final class ActionSpec {
        final String label;
        final Style style;
        final ActionClick click;
        Button createdBtn;

        ActionSpec(String label, Style style, ActionClick click) {
            this.label = label;
            this.style = style;
            this.click = click;
        }
    }

    private final Activity activity;
    private String title;
    private String message;
    private View customBody;
    private Runnable onDismiss;
    private boolean cancelable = true;
    private final List<ActionSpec> actions = new ArrayList<>();

    public M3Dialog(Activity activity) { this.activity = activity; }
    public M3Dialog setTitle(int resId) { this.title = activity.getString(resId); return this; }
    public M3Dialog setTitle(String title) { this.title = title; return this; }
    public M3Dialog setMessage(int resId) { this.message = activity.getString(resId); return this; }
    public M3Dialog setMessage(String message) { this.message = message; return this; }
    public M3Dialog setView(View view) { this.customBody = view; return this; }
    public M3Dialog setCancelable(boolean cancelable) { this.cancelable = cancelable; return this; }
    public M3Dialog setOnDismiss(Runnable onDismiss) { this.onDismiss = onDismiss; return this; }
    public M3Dialog addAction(int labelRes, Style style, ActionClick click) { return addAction(activity.getString(labelRes), style, click); }
    public M3Dialog addAction(String label, Style style, ActionClick click) { actions.add(new ActionSpec(label, style, click)); return this; }

    public Button getActionButton(int index) {
        if (index < 0 || index >= actions.size()) return null;
        return actions.get(index).createdBtn;
    }

    public Dialog show() {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return null;
        final Dialog dialog = new Dialog(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCancelable(cancelable);

        View root = LayoutInflater.from(activity).inflate(R.layout.dialog_m3_base, null);
        TextView tvTitle = root.findViewById(R.id.tvDialogTitle);
        TextView tvMsg = root.findViewById(R.id.tvDialogMessage);
        FrameLayout bodySlot = root.findViewById(R.id.dialogBodySlot);
        ScrollView scroll = root.findViewById(R.id.dialogScroll);
        LinearLayout actionsContainer = root.findViewById(R.id.dialogActionsContainer);

        if (title != null && !title.isEmpty()) { tvTitle.setText(title); tvTitle.setVisibility(View.VISIBLE); }
        else tvTitle.setVisibility(View.GONE);

        boolean hasContent = false;
        if (message != null && !message.isEmpty()) { tvMsg.setText(message); tvMsg.setVisibility(View.VISIBLE); hasContent = true; }
        else tvMsg.setVisibility(View.GONE);

        if (customBody != null) { bodySlot.addView(customBody); bodySlot.setVisibility(View.VISIBLE); hasContent = true; }
        else bodySlot.setVisibility(View.GONE);

        scroll.setVisibility(hasContent ? View.VISIBLE : View.GONE);

        float dp = activity.getResources().getDisplayMetrics().density;
        int screenH = activity.getResources().getDisplayMetrics().heightPixels;
        int maxScrollH = Math.round(screenH * 0.46f);
        scroll.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if ((b - t) > maxScrollH) {
                ViewGroup.LayoutParams lp = scroll.getLayoutParams();
                if (lp.height != maxScrollH) {
                    lp.height = maxScrollH;
                    scroll.setLayoutParams(lp);
                }
            }
        });

        if (actions.isEmpty()) {
            actionsContainer.setVisibility(View.GONE);
        } else {
            int btnH = Math.round(40f * dp);
            int gap = Math.round(8f * dp);
            int padH = Math.round(16f * dp);

            // If 4+ actions (like LocalSend + SpotCast + Transfer + Close), split into 2 neat rows so pills never squeeze!
            if (actions.size() >= 4) {
                LinearLayout row1 = makeRow(Gravity.END);
                LinearLayout row2 = makeRow(Gravity.END);
                LinearLayout.LayoutParams r2lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                r2lp.topMargin = gap;
                row2.setLayoutParams(r2lp);

                int split = actions.size() - 1;
                for (int i = 0; i < split; i++) {
                    Button b = buildPillButton(actions.get(i), dialog, btnH, Math.round(13f * dp), i > 0 ? gap : 0);
                    row1.addView(b);
                }
                Button closeB = buildPillButton(actions.get(split), dialog, btnH, padH, 0);
                row2.addView(closeB);
                actionsContainer.addView(row1);
                actionsContainer.addView(row2);
            } else {
                LinearLayout row = makeRow(Gravity.END);
                int usePad = actions.size() == 3 ? Math.round(13f * dp) : padH;
                for (int i = 0; i < actions.size(); i++) {
                    row.addView(buildPillButton(actions.get(i), dialog, btnH, usePad, i > 0 ? gap : 0));
                }
                actionsContainer.addView(row);
            }
        }

        if (onDismiss != null) dialog.setOnDismissListener(d -> onDismiss.run());
        dialog.setContentView(root);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int screenW = activity.getResources().getDisplayMetrics().widthPixels;
            w.setLayout(Math.min(Math.round(screenW * 0.92f), Math.round(430f * dp)), ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dialog.show();
        UiMotion.animateDialogEnter(root);
        return dialog;
    }

    private LinearLayout makeRow(int gravity) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(gravity | Gravity.CENTER_VERTICAL);
        row.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private Button buildPillButton(ActionSpec spec, Dialog dialog, int btnH, int padH, int marginStart) {
        Button btn = new Button(activity);
        spec.createdBtn = btn;
        btn.setText(spec.label);
        btn.setAllCaps(false);
        btn.setTextSize(13.5f);
        btn.setTypeface(null, android.graphics.Typeface.BOLD);
        btn.setStateListAnimator(null);
        btn.setMinWidth(0);
        btn.setMinimumWidth(0);
        btn.setPadding(padH, 0, padH, 0);
        btn.setGravity(Gravity.CENTER);
        btn.setMaxLines(1);

        switch (spec.style) {
            case FILLED:
                btn.setBackgroundResource(R.drawable.bg_m3_btn_filled);
                btn.setTextColor(activity.getColor(R.color.m3_on_primary));
                break;
            case TONAL:
                btn.setBackgroundResource(R.drawable.bg_m3_btn_tonal);
                btn.setTextColor(activity.getColor(R.color.m3_on_secondary_container));
                break;
            case ERROR:
                btn.setBackgroundResource(R.drawable.bg_m3_btn_error);
                btn.setTextColor(activity.getColor(R.color.m3_on_error_container));
                break;
            default:
                btn.setBackgroundResource(R.drawable.bg_m3_btn_outlined);
                btn.setTextColor(activity.getColor(R.color.m3_on_surface));
                break;
        }
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, btnH);
        lp.setMarginStart(marginStart);
        btn.setLayoutParams(lp);
        UiMotion.attachPressSpring(btn);
        btn.setOnClickListener(v -> {
            if (spec.click != null) spec.click.onClick(dialog);
            else dialog.dismiss();
        });
        return btn;
    }
}
