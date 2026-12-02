package com.tuankiet.myapplication.util;

import android.content.Context;
import android.content.res.ColorStateList;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.tuankiet.myapplication.R;

/**
 * Helper tạo BottomSheetDialog đồng bộ cho xác nhận, thông báo, báo lỗi và trạng thái đang xử lý.
 */
public final class AppDialogHelper {

    private AppDialogHelper() {}

    public static BottomSheetDialog showConfirmSheet(
            @NonNull Context context,
            @NonNull String title,
            @NonNull String message,
            @NonNull String positiveText,
            @NonNull String negativeText,
            boolean isDanger,
            @Nullable Runnable onConfirm
    ) {
        return showSheet(context, title, message, positiveText, negativeText, null, isDanger, false, onConfirm, null, null);
    }

    public static BottomSheetDialog showInfoSheet(
            @NonNull Context context,
            @NonNull String title,
            @NonNull String message,
            @NonNull String positiveText,
            @Nullable String negativeText,
            @Nullable Runnable onPositive,
            @Nullable Runnable onNegative
    ) {
        return showSheet(context, title, message, positiveText, negativeText, null, false, false, onPositive, onNegative, null);
    }

    public static BottomSheetDialog showActionSheet(
            @NonNull Context context,
            @NonNull String title,
            @NonNull String message,
            @NonNull String positiveText,
            @Nullable String negativeText,
            @Nullable String neutralText,
            @Nullable Runnable onPositive,
            @Nullable Runnable onNegative,
            @Nullable Runnable onNeutral
    ) {
        return showSheet(context, title, message, positiveText, negativeText, neutralText, false, false, onPositive, onNegative, onNeutral);
    }

    public static BottomSheetDialog showLoadingSheet(
            @NonNull Context context,
            @NonNull String title,
            @NonNull String message
    ) {
        return showSheet(context, title, message, "", null, null, false, true, null, null, null);
    }

    private static BottomSheetDialog showSheet(
            @NonNull Context context,
            @NonNull String title,
            @NonNull String message,
            @NonNull String positiveText,
            @Nullable String negativeText,
            @Nullable String neutralText,
            boolean isDanger,
            boolean isLoading,
            @Nullable Runnable onPositive,
            @Nullable Runnable onNegative,
            @Nullable Runnable onNeutral
    ) {
        BottomSheetDialog dialog = new BottomSheetDialog(context);
        View view = LayoutInflater.from(context).inflate(R.layout.dialog_action_sheet, null);
        dialog.setContentView(view);

        TextView tvTitle = view.findViewById(R.id.tvSheetTitle);
        TextView tvMessage = view.findViewById(R.id.tvSheetMessage);
        ProgressBar pbLoading = view.findViewById(R.id.pbSheetLoading);
        View layoutActions = view.findViewById(R.id.layoutSheetActions);
        MaterialButton btnPositive = view.findViewById(R.id.btnSheetPositive);
        MaterialButton btnNegative = view.findViewById(R.id.btnSheetNegative);
        MaterialButton btnNeutral = view.findViewById(R.id.btnSheetNeutral);

        tvTitle.setText(title);
        if (message == null || message.trim().isEmpty()) {
            tvMessage.setVisibility(View.GONE);
        } else {
            tvMessage.setVisibility(View.VISIBLE);
            tvMessage.setText(message);
        }

        if (isLoading) {
            pbLoading.setVisibility(View.VISIBLE);
            layoutActions.setVisibility(View.GONE);
            btnNeutral.setVisibility(View.GONE);
            dialog.setCancelable(false);
        } else {
            pbLoading.setVisibility(View.GONE);
            layoutActions.setVisibility(View.VISIBLE);

            btnPositive.setText(positiveText);
            if (isDanger) {
                btnPositive.setBackgroundTintList(ColorStateList.valueOf(
                        ContextCompat.getColor(context, R.color.status_red)));
            }
            btnPositive.setOnClickListener(v -> {
                dialog.dismiss();
                if (onPositive != null) {
                    onPositive.run();
                }
            });

            if (negativeText != null && !negativeText.trim().isEmpty()) {
                btnNegative.setVisibility(View.VISIBLE);
                btnNegative.setText(negativeText);
                btnNegative.setOnClickListener(v -> {
                    dialog.dismiss();
                    if (onNegative != null) {
                        onNegative.run();
                    }
                });
            } else {
                btnNegative.setVisibility(View.GONE);
            }

            if (neutralText != null && !neutralText.trim().isEmpty()) {
                btnNeutral.setVisibility(View.VISIBLE);
                btnNeutral.setText(neutralText);
                btnNeutral.setOnClickListener(v -> {
                    dialog.dismiss();
                    if (onNeutral != null) {
                        onNeutral.run();
                    }
                });
            } else {
                btnNeutral.setVisibility(View.GONE);
            }
        }

        dialog.show();
        return dialog;
    }
}
