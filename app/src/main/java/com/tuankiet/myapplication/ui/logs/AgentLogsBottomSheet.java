package com.tuankiet.myapplication.ui.logs;

import android.app.Dialog;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.fragment.app.FragmentActivity;
import androidx.fragment.app.FragmentManager;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.tuankiet.myapplication.R;
import com.tuankiet.myapplication.data.DatabaseHelper;
import com.tuankiet.myapplication.databinding.DialogAgentLogsBinding;
import com.tuankiet.myapplication.model.AgentLog;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * BottomSheetDialogFragment hiển thị Nhật ký hoạt động AI Agent (F2 - Issue #23/#69):
 * Tổng hợp số bước, token, chi phí ($) và danh sách log chi tiết từ SQLite trên background thread.
 */
public class AgentLogsBottomSheet extends BottomSheetDialogFragment {

    public static final String TAG = "AgentLogsBottomSheet";

    private DialogAgentLogsBinding binding;
    private AgentLogAdapter adapter;
    private ExecutorService dbExecutor;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public static void show(@Nullable FragmentManager fragmentManager) {
        if (fragmentManager == null || fragmentManager.isStateSaved()) return;
        if (fragmentManager.findFragmentByTag(TAG) != null) return;
        new AgentLogsBottomSheet().show(fragmentManager, TAG);
    }

    public static void show(@Nullable Context context, @Nullable LayoutInflater inflater) {
        if (context instanceof FragmentActivity) {
            show(((FragmentActivity) context).getSupportFragmentManager());
        }
    }

    public static int calculateTotalTokens(@Nullable List<AgentLog> logs) {
        if (logs == null) return 0;
        int totalTokens = 0;
        for (AgentLog log : logs) {
            if (log != null && log.getTokensUsed() > 0) {
                totalTokens += log.getTokensUsed();
            }
        }
        return totalTokens;
    }

    public static double calculateTotalCostUsd(@Nullable List<AgentLog> logs) {
        if (logs == null) return 0.0;
        double totalCost = 0.0;
        for (AgentLog log : logs) {
            if (log != null && log.getCostEstimate() > 0.0) {
                totalCost += log.getCostEstimate();
            }
        }
        return Math.max(0.0, totalCost);
    }

    @NonNull
    @Override
    public Dialog onCreateDialog(@Nullable Bundle savedInstanceState) {
        BottomSheetDialog dialog = (BottomSheetDialog) super.onCreateDialog(savedInstanceState);
        dialog.setOnShowListener(d -> {
            View sheet = dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
            if (sheet != null) {
                BottomSheetBehavior<View> behavior = BottomSheetBehavior.from(sheet);
                behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
                behavior.setSkipCollapsed(true);
                ViewGroup.LayoutParams lp = sheet.getLayoutParams();
                if (lp != null) {
                    lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                    sheet.setLayoutParams(lp);
                }
            }
        });
        return dialog;
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        binding = DialogAgentLogsBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        dbExecutor = Executors.newSingleThreadExecutor();
        adapter = new AgentLogAdapter();
        binding.rvAgentLogs.setLayoutManager(new LinearLayoutManager(requireContext()));
        binding.rvAgentLogs.setAdapter(adapter);

        binding.btnClearLogs.setOnClickListener(v -> {
            if (!isAdded()) return;
            Context ctx = requireContext();
            new AlertDialog.Builder(ctx)
                    .setTitle(ctx.getString(R.string.message_clear_all_ai_logs))
                    .setMessage(ctx.getString(R.string.message_saved_prompts_results_tokens_and_costs_will_be_removed_from_this_))
                    .setPositiveButton(ctx.getString(R.string.message_clear_all), (d, which) -> clearLogsAsync())
                    .setNegativeButton(ctx.getString(R.string.message_cancel), null)
                    .show();
        });

        binding.btnCloseLogs.setOnClickListener(v -> dismissAllowingStateLoss());
        reloadLogsAsync();
    }

    private void reloadLogsAsync() {
        Context appContext = getContext() != null ? getContext().getApplicationContext() : null;
        if (appContext == null || dbExecutor == null || dbExecutor.isShutdown()) return;
        dbExecutor.execute(() -> {
            List<AgentLog> logs = DatabaseHelper.getInstance(appContext).getAllLogs();
            final List<AgentLog> safeLogs = logs != null ? logs : Collections.emptyList();
            final int totalTokens = calculateTotalTokens(safeLogs);
            final double totalCost = calculateTotalCostUsd(safeLogs);
            mainHandler.post(() -> {
                if (binding == null || !isAdded()) return;
                adapter.setLogs(safeLogs);
                binding.tvLogTotalCount.setText(safeLogs.size() + getString(R.string.message_steps));
                binding.tvLogTotalTokens.setText(String.format(Locale.US, "%,d tok", totalTokens));
                binding.tvLogTotalCost.setText(String.format(Locale.US, "$%.4f", totalCost));

                boolean isEmpty = safeLogs.isEmpty();
                binding.layoutEmptyLogs.setVisibility(isEmpty ? View.VISIBLE : View.GONE);
                binding.rvAgentLogs.setVisibility(isEmpty ? View.GONE : View.VISIBLE);
                binding.btnClearLogs.setEnabled(!isEmpty);
                binding.btnClearLogs.setAlpha(isEmpty ? 0.4f : 1.0f);
            });
        });
    }

    private void clearLogsAsync() {
        Context appContext = getContext() != null ? getContext().getApplicationContext() : null;
        if (appContext == null || dbExecutor == null || dbExecutor.isShutdown()) return;
        dbExecutor.execute(() -> {
            DatabaseHelper.getInstance(appContext).clearAllLogs();
            mainHandler.post(() -> {
                if (!isAdded()) return;
                reloadLogsAsync();
                Toast.makeText(requireContext(), getString(R.string.message_all_ai_logs_cleared), Toast.LENGTH_SHORT).show();
            });
        });
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        if (dbExecutor != null) {
            dbExecutor.shutdownNow();
            dbExecutor = null;
        }
        binding = null;
    }
}
