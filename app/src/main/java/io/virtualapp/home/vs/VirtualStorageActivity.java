package io.virtualapp.home.vs;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.SwitchCompat;
import androidx.appcompat.widget.Toolbar;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.client.ipc.VirtualStorageManager;
import com.lody.virtual.remote.InstalledAppInfo;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import io.virtualapp.R;
import io.virtualapp.abs.ui.VActivity;
import io.virtualapp.abs.ui.VUiKit;

public class VirtualStorageActivity extends VActivity {

    private RecyclerView mRecyclerView;
    private ProgressBar mLoadingView;
    private View mEmptyView;
    private StorageAdapter mAdapter;
    private final List<StorageItem> mItems = new ArrayList<>();

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_virtual_storage);
        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        ActionBar actionBar = getSupportActionBar();
        if (actionBar != null) {
            actionBar.setDisplayHomeAsUpEnabled(true);
            actionBar.setTitle(R.string.vs_title);
        }

        mRecyclerView = findViewById(R.id.vs_recycler);
        mLoadingView = findViewById(R.id.vs_loading);
        mEmptyView = findViewById(R.id.vs_empty);

        mRecyclerView.setLayoutManager(new LinearLayoutManager(this));
        mAdapter = new StorageAdapter();
        mRecyclerView.setAdapter(mAdapter);

        loadApps();
    }

    private File getDefaultStorageDir(String packageName, int userId) {
        File base = getExternalFilesDir("virtual_storage");
        if (base == null) {
            base = new File(getFilesDir(), "virtual_storage");
        }
        return new File(base, userId + File.separator + packageName);
    }

    private void loadApps() {
        mLoadingView.setVisibility(View.VISIBLE);
        mEmptyView.setVisibility(View.GONE);
        VUiKit.defer().when(() -> {
            List<StorageItem> result = new ArrayList<>();
            List<InstalledAppInfo> infos = VirtualCore.get().getInstalledApps(0);
            PackageManager pm = getPackageManager();
            VirtualStorageManager vsManager = VirtualStorageManager.get();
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
                    StorageItem item = new StorageItem();
                    item.packageName = info.packageName;
                    item.userId = userId;
                    item.name = label;
                    item.icon = icon;
                    String path = vsManager.getVirtualStorage(info.packageName, userId);
                    if (TextUtils.isEmpty(path)) {
                        path = getDefaultStorageDir(info.packageName, userId).getAbsolutePath();
                    }
                    item.vsPath = path;
                    item.enabled = vsManager.isVirtualStorageEnable(info.packageName, userId);
                    item.sizeBytes = computeDirectorySize(new File(path));
                    result.add(item);
                }
            }
            return result;
        }).done(result -> {
            mLoadingView.setVisibility(View.GONE);
            mItems.clear();
            mItems.addAll(result);
            mAdapter.notifyDataSetChanged();
            mEmptyView.setVisibility(mItems.isEmpty() ? View.VISIBLE : View.GONE);
        }).fail(err -> {
            if (err != null) {
                err.printStackTrace();
            }
            mLoadingView.setVisibility(View.GONE);
            mEmptyView.setVisibility(mItems.isEmpty() ? View.VISIBLE : View.GONE);
        });
    }

    private static long computeDirectorySize(File dir) {
        if (dir == null || !dir.exists()) {
            return 0L;
        }
        if (dir.isFile()) {
            return dir.length();
        }
        long total = 0L;
        File[] children = dir.listFiles();
        if (children != null) {
            for (File child : children) {
                total += computeDirectorySize(child);
            }
        }
        return total;
    }

    private static void deleteContents(File dir) {
        if (dir == null || !dir.exists()) {
            return;
        }
        File[] children = dir.listFiles();
        if (children != null) {
            for (File child : children) {
                if (child.isDirectory()) {
                    deleteContents(child);
                }
                child.delete();
            }
        }
    }

    private void showEditPathDialog(StorageItem item, int position) {
        final EditText input = new EditText(this);
        input.setText(item.vsPath);
        input.setSelection(input.getText().length());
        int pad = VUiKit.dpToPx(this, 16);
        input.setPadding(pad, pad, pad, pad);

        new AlertDialog.Builder(this)
                .setTitle(R.string.vs_edit_path_title)
                .setView(input)
                .setPositiveButton(R.string.save, (dialog, which) -> {
                    String newPath = input.getText().toString().trim();
                    if (TextUtils.isEmpty(newPath)) {
                        Toast.makeText(this, R.string.vs_path_invalid, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    VUiKit.defer().when(() -> {
                        File dir = new File(newPath);
                        if (!dir.exists()) {
                            dir.mkdirs();
                        }
                        VirtualStorageManager.get().setVirtualStorage(item.packageName, item.userId, newPath);
                        return computeDirectorySize(dir);
                    }).done(size -> {
                        item.vsPath = newPath;
                        item.sizeBytes = size;
                        mAdapter.notifyItemChanged(position);
                        Toast.makeText(this, R.string.vs_path_saved, Toast.LENGTH_SHORT).show();
                    });
                })
                .setNeutralButton(R.string.vs_reset_default, (dialog, which) -> {
                    String defPath = getDefaultStorageDir(item.packageName, item.userId).getAbsolutePath();
                    VUiKit.defer().when(() -> {
                        File dir = new File(defPath);
                        if (!dir.exists()) {
                            dir.mkdirs();
                        }
                        VirtualStorageManager.get().setVirtualStorage(item.packageName, item.userId, defPath);
                        return computeDirectorySize(dir);
                    }).done(size -> {
                        item.vsPath = defPath;
                        item.sizeBytes = size;
                        mAdapter.notifyItemChanged(position);
                        Toast.makeText(this, R.string.vs_path_saved, Toast.LENGTH_SHORT).show();
                    });
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void confirmClearData(StorageItem item, int position) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.vs_clear_confirm_title)
                .setMessage(getString(R.string.vs_clear_confirm_msg, item.name))
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    VUiKit.defer().when(() -> {
                        deleteContents(new File(item.vsPath));
                        return computeDirectorySize(new File(item.vsPath));
                    }).done(size -> {
                        item.sizeBytes = size;
                        mAdapter.notifyItemChanged(position);
                        Toast.makeText(this, R.string.vs_cleared, Toast.LENGTH_SHORT).show();
                    });
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private static class StorageItem {
        String packageName;
        int userId;
        String name;
        Drawable icon;
        String vsPath;
        boolean enabled;
        long sizeBytes;
    }

    private class StorageAdapter extends RecyclerView.Adapter<StorageHolder> {

        @NonNull
        @Override
        public StorageHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.item_virtual_storage, parent, false);
            return new StorageHolder(view);
        }

        @Override
        public void onBindViewHolder(@NonNull StorageHolder holder, int position) {
            StorageItem item = mItems.get(position);
            holder.iconView.setImageDrawable(item.icon);
            holder.nameView.setText(item.name);
            if (item.userId > 0) {
                holder.badgeView.setVisibility(View.VISIBLE);
                holder.badgeView.setText(getString(R.string.space_tag, item.userId + 1));
            } else {
                holder.badgeView.setVisibility(View.GONE);
            }
            holder.stateView.setText(item.enabled ? R.string.vs_state_enabled : R.string.vs_state_disabled);
            holder.pathView.setText(getString(R.string.vs_path_label, item.vsPath));
            String formattedSize = Formatter.formatFileSize(VirtualStorageActivity.this, item.sizeBytes);
            holder.sizeView.setText(getString(R.string.vs_size_label, formattedSize));

            holder.switchView.setOnCheckedChangeListener(null);
            holder.switchView.setChecked(item.enabled);
            holder.switchView.setOnCheckedChangeListener((buttonView, isChecked) -> {
                item.enabled = isChecked;
                holder.stateView.setText(isChecked ? R.string.vs_state_enabled : R.string.vs_state_disabled);
                VUiKit.defer().when(() -> {
                    VirtualStorageManager vs = VirtualStorageManager.get();
                    if (isChecked) {
                        File dir = new File(item.vsPath);
                        if (!dir.exists()) {
                            dir.mkdirs();
                        }
                        vs.setVirtualStorage(item.packageName, item.userId, item.vsPath);
                    }
                    vs.setVirtualStorageState(item.packageName, item.userId, isChecked);
                });
            });

            holder.editPathBtn.setOnClickListener(v -> {
                int pos = holder.getBindingAdapterPosition();
                if (pos != RecyclerView.NO_POSITION) {
                    showEditPathDialog(mItems.get(pos), pos);
                }
            });

            holder.clearBtn.setOnClickListener(v -> {
                int pos = holder.getBindingAdapterPosition();
                if (pos != RecyclerView.NO_POSITION) {
                    confirmClearData(mItems.get(pos), pos);
                }
            });
        }

        @Override
        public int getItemCount() {
            return mItems.size();
        }
    }

    private static class StorageHolder extends RecyclerView.ViewHolder {
        final ImageView iconView;
        final TextView nameView;
        final TextView badgeView;
        final TextView stateView;
        final TextView pathView;
        final TextView sizeView;
        final SwitchCompat switchView;
        final Button editPathBtn;
        final Button clearBtn;

        StorageHolder(@NonNull View itemView) {
            super(itemView);
            iconView = itemView.findViewById(R.id.vs_app_icon);
            nameView = itemView.findViewById(R.id.vs_app_name);
            badgeView = itemView.findViewById(R.id.vs_space_badge);
            stateView = itemView.findViewById(R.id.vs_state_label);
            pathView = itemView.findViewById(R.id.vs_path_text);
            sizeView = itemView.findViewById(R.id.vs_size_text);
            switchView = itemView.findViewById(R.id.vs_switch);
            editPathBtn = itemView.findViewById(R.id.vs_btn_edit_path);
            clearBtn = itemView.findViewById(R.id.vs_btn_clear);
        }
    }
}
