package io.virtualapp.home.notification;

import android.Manifest;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.widget.SwitchCompat;
import androidx.appcompat.widget.Toolbar;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.client.ipc.VNotificationManager;
import com.lody.virtual.remote.InstalledAppInfo;

import java.util.ArrayList;
import java.util.List;

import io.virtualapp.R;
import io.virtualapp.abs.ui.VActivity;
import io.virtualapp.abs.ui.VUiKit;

public class NotificationSettingsActivity extends VActivity {

    private View mPermissionBanner;
    private View mQuickBar;
    private RecyclerView mRecyclerView;
    private ProgressBar mLoadingView;
    private View mEmptyView;
    private NotificationAdapter mAdapter;
    private final List<NotifAppItem> mItems = new ArrayList<>();

    private final ActivityResultLauncher<String> mRequestPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), isGranted -> {
                updatePermissionBanner();
                if (isGranted) {
                    Toast.makeText(this, R.string.notif_permission_granted, Toast.LENGTH_SHORT).show();
                }
            });

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_notification_settings);
        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        ActionBar actionBar = getSupportActionBar();
        if (actionBar != null) {
            actionBar.setDisplayHomeAsUpEnabled(true);
            actionBar.setTitle(R.string.notif_title);
        }

        mPermissionBanner = findViewById(R.id.notif_permission_banner);
        mQuickBar = findViewById(R.id.notif_quick_bar);
        mRecyclerView = findViewById(R.id.notif_recycler);
        mLoadingView = findViewById(R.id.notif_loading);
        mEmptyView = findViewById(R.id.notif_empty);

        Button grantBtn = findViewById(R.id.notif_btn_grant_permission);
        grantBtn.setOnClickListener(v -> {
            if (Build.VERSION.SDK_INT >= 33) {
                mRequestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
            }
        });

        findViewById(R.id.notif_btn_allow_all).setOnClickListener(v -> setAllNotifications(true));
        findViewById(R.id.notif_btn_mute_all).setOnClickListener(v -> setAllNotifications(false));

        mRecyclerView.setLayoutManager(new LinearLayoutManager(this));
        mAdapter = new NotificationAdapter();
        mRecyclerView.setAdapter(mAdapter);

        updatePermissionBanner();
        loadApps();
    }

    @Override
    protected void onResume() {
        super.onResume();
        updatePermissionBanner();
    }

    private void updatePermissionBanner() {
        if (Build.VERSION.SDK_INT >= 33) {
            boolean granted = ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED;
            mPermissionBanner.setVisibility(granted ? View.GONE : View.VISIBLE);
        } else {
            mPermissionBanner.setVisibility(View.GONE);
        }
    }

    private void setAllNotifications(boolean enable) {
        if (mItems.isEmpty()) {
            return;
        }
        final List<NotifAppItem> snapshot = new ArrayList<>(mItems);
        for (NotifAppItem item : snapshot) {
            item.enabled = enable;
        }
        mAdapter.notifyDataSetChanged();
        VUiKit.defer().when(() -> {
            VNotificationManager manager = VNotificationManager.get();
            for (NotifAppItem item : snapshot) {
                manager.setNotificationsEnabledForPackage(item.packageName, enable, item.userId);
                if (!enable) {
                    manager.cancelAllNotification(item.packageName, item.userId);
                }
            }
        });
    }

    private void loadApps() {
        mLoadingView.setVisibility(View.VISIBLE);
        mEmptyView.setVisibility(View.GONE);
        VUiKit.defer().when(() -> {
            List<NotifAppItem> result = new ArrayList<>();
            List<InstalledAppInfo> infos = VirtualCore.get().getInstalledApps(0);
            PackageManager pm = getPackageManager();
            VNotificationManager manager = VNotificationManager.get();
            for (InstalledAppInfo info : infos) {
                if (!VirtualCore.get().isPackageLaunchable(info.packageName)) {
                    continue;
                }
                int[] users = info.getInstalledUsers();
                if (users == null || users.length == 0) {
                    users = new int[]{0};
                }
                ApplicationInfo appInfo = info.getApplicationInfo(users[0]);
                String label = info.packageName;
                Drawable icon = null;
                if (appInfo != null) {
                    try {
                        CharSequence seq = appInfo.loadLabel(pm);
                        if (!TextUtils.isEmpty(seq)) {
                            label = seq.toString();
                        }
                        icon = appInfo.loadIcon(pm);
                    } catch (Throwable ignored) {
                    }
                }
                for (int userId : users) {
                    NotifAppItem item = new NotifAppItem();
                    item.packageName = info.packageName;
                    item.userId = userId;
                    item.name = label;
                    item.icon = icon;
                    item.enabled = manager.areNotificationsEnabledForPackage(info.packageName, userId);
                    result.add(item);
                }
            }
            return result;
        }).done(result -> {
            mLoadingView.setVisibility(View.GONE);
            mItems.clear();
            mItems.addAll(result);
            mAdapter.notifyDataSetChanged();
            boolean empty = mItems.isEmpty();
            mEmptyView.setVisibility(empty ? View.VISIBLE : View.GONE);
            mQuickBar.setVisibility(empty ? View.GONE : View.VISIBLE);
        }).fail(err -> {
            if (err != null) {
                err.printStackTrace();
            }
            mLoadingView.setVisibility(View.GONE);
            mEmptyView.setVisibility(mItems.isEmpty() ? View.VISIBLE : View.GONE);
        });
    }

    private static class NotifAppItem {
        String packageName;
        int userId;
        String name;
        Drawable icon;
        boolean enabled;
    }

    private class NotificationAdapter extends RecyclerView.Adapter<NotificationHolder> {

        @NonNull
        @Override
        public NotificationHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_notification_app, parent, false);
            return new NotificationHolder(view);
        }

        @Override
        public void onBindViewHolder(@NonNull NotificationHolder holder, int position) {
            NotifAppItem item = mItems.get(position);
            holder.iconView.setImageDrawable(item.icon);
            holder.nameView.setText(item.name);
            if (item.userId > 0) {
                holder.badgeView.setVisibility(View.VISIBLE);
                holder.badgeView.setText(getString(R.string.space_tag, item.userId + 1));
            } else {
                holder.badgeView.setVisibility(View.GONE);
            }
            holder.statusView.setText(item.enabled ? R.string.notif_allowed : R.string.notif_muted);

            holder.switchView.setOnCheckedChangeListener(null);
            holder.switchView.setChecked(item.enabled);
            holder.switchView.setOnCheckedChangeListener((buttonView, isChecked) -> {
                item.enabled = isChecked;
                holder.statusView.setText(isChecked ? R.string.notif_allowed : R.string.notif_muted);
                VUiKit.defer().when(() -> {
                    VNotificationManager.get().setNotificationsEnabledForPackage(item.packageName, isChecked, item.userId);
                    if (!isChecked) {
                        VNotificationManager.get().cancelAllNotification(item.packageName, item.userId);
                    }
                });
            });

            holder.clearBtn.setOnClickListener(v -> {
                VUiKit.defer().when(() ->
                        VNotificationManager.get().cancelAllNotification(item.packageName, item.userId)
                ).done(res -> Toast.makeText(
                        NotificationSettingsActivity.this,
                        getString(R.string.notif_cleared, item.name),
                        Toast.LENGTH_SHORT
                ).show());
            });
        }

        @Override
        public int getItemCount() {
            return mItems.size();
        }
    }

    private static class NotificationHolder extends RecyclerView.ViewHolder {
        final ImageView iconView;
        final TextView nameView;
        final TextView badgeView;
        final TextView statusView;
        final Button clearBtn;
        final SwitchCompat switchView;

        NotificationHolder(@NonNull View itemView) {
            super(itemView);
            iconView = itemView.findViewById(R.id.notif_app_icon);
            nameView = itemView.findViewById(R.id.notif_app_name);
            badgeView = itemView.findViewById(R.id.notif_space_badge);
            statusView = itemView.findViewById(R.id.notif_status_text);
            clearBtn = itemView.findViewById(R.id.notif_btn_clear);
            switchView = itemView.findViewById(R.id.notif_switch);
        }
    }
}
