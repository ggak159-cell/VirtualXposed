package io.virtualapp.home;

import android.app.ProgressDialog;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.Toolbar;

import com.lody.virtual.GmsSupport;
import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.os.VUserInfo;
import com.lody.virtual.os.VUserManager;
import com.lody.virtual.sandxposed.XposedConfig;

import java.util.List;

import io.virtualapp.BuildConfig;
import io.virtualapp.R;
import io.virtualapp.abs.ui.VActivity;
import io.virtualapp.abs.ui.VUiKit;
import io.virtualapp.sandxposed.XposedConfigComponent;

public class SettingsActivity extends VActivity {

    private TextView mGmsStatusView;
    private Button mGmsButton;
    private LinearLayout mSpacesContainer;
    private TextView mXposedStatusView;
    private TextView mAppsCountView;
    private final XposedConfig mXposedConfig = new XposedConfigComponent();

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);
        Toolbar toolbar = findViewById(R.id.toolbar);
        setSupportActionBar(toolbar);
        ActionBar actionBar = getSupportActionBar();
        if (actionBar != null) {
            actionBar.setDisplayHomeAsUpEnabled(true);
            actionBar.setTitle(R.string.settings_title);
        }

        mGmsStatusView = findViewById(R.id.settings_gms_status);
        mGmsButton = findViewById(R.id.settings_btn_gms);
        mSpacesContainer = findViewById(R.id.settings_spaces_container);
        mXposedStatusView = findViewById(R.id.settings_xposed_status);
        mAppsCountView = findViewById(R.id.settings_info_apps);

        TextView versionView = findViewById(R.id.settings_info_version);
        versionView.setText(getString(R.string.settings_info_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE));

        TextView androidView = findViewById(R.id.settings_info_android);
        androidView.setText(getString(R.string.settings_info_android, Build.VERSION.RELEASE, Build.VERSION.SDK_INT));

        mGmsButton.setOnClickListener(v -> installGms());
        findViewById(R.id.settings_btn_add_space).setOnClickListener(v -> showCreateSpaceDialog());
        findViewById(R.id.settings_row_xposed).setOnClickListener(v ->
                startActivity(new Intent(this, XposedManagerActivity.class)));
        findViewById(R.id.settings_row_kill_all).setOnClickListener(v -> confirmKillAllApps());

        refreshState();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshXposedAndInfo();
    }

    private void refreshState() {
        refreshGmsState();
        refreshSpaces();
        refreshXposedAndInfo();
    }

    private void refreshGmsState() {
        VUiKit.defer().when(() -> {
            boolean installed = GmsSupport.isGoogleFrameworkInstalled();
            boolean outsideExists = GmsSupport.isOutsideGoogleFrameworkExist();
            return new boolean[]{installed, outsideExists};
        }).done(flags -> {
            boolean installed = flags[0];
            boolean outsideExists = flags[1];
            if (installed) {
                mGmsStatusView.setText(R.string.settings_gms_installed);
                mGmsButton.setText(R.string.settings_gms_reinstall);
                mGmsButton.setEnabled(outsideExists);
                mGmsButton.setAlpha(outsideExists ? 1f : 0.5f);
            } else if (outsideExists) {
                mGmsStatusView.setText(R.string.settings_gms_available);
                mGmsButton.setText(R.string.settings_gms_install);
                mGmsButton.setEnabled(true);
                mGmsButton.setAlpha(1f);
            } else {
                mGmsStatusView.setText(R.string.settings_gms_unavailable);
                mGmsButton.setText(R.string.settings_gms_install);
                mGmsButton.setEnabled(false);
                mGmsButton.setAlpha(0.5f);
            }
        });
    }

    private void installGms() {
        ProgressDialog dialog = ProgressDialog.show(this, null, getString(R.string.settings_gms_installing), true, false);
        VUiKit.defer().when(() -> {
            List<VUserInfo> users = VUserManager.get().getUsers();
            if (users == null || users.isEmpty()) {
                GmsSupport.installGApps(0);
            } else {
                for (VUserInfo user : users) {
                    GmsSupport.installGApps(user.id);
                }
            }
        }).done(res -> {
            dialog.dismiss();
            setResult(RESULT_OK);
            refreshState();
            Toast.makeText(this, R.string.settings_gms_success, Toast.LENGTH_SHORT).show();
        }).fail(err -> {
            dialog.dismiss();
            if (err != null) {
                err.printStackTrace();
            }
        });
    }

    private void refreshSpaces() {
        VUiKit.defer().when(() -> VUserManager.get().getUsers())
                .done(users -> {
                    mSpacesContainer.removeAllViews();
                    if (users == null || users.isEmpty()) {
                        return;
                    }
                    LayoutInflater inflater = LayoutInflater.from(this);
                    for (VUserInfo user : users) {
                        View row = inflater.inflate(R.layout.item_settings_space, mSpacesContainer, false);
                        TextView nameView = row.findViewById(R.id.space_item_name);
                        TextView badgeView = row.findViewById(R.id.space_item_badge);
                        TextView metaView = row.findViewById(R.id.space_item_meta);
                        Button removeBtn = row.findViewById(R.id.space_item_remove);

                        nameView.setText(user.name);
                        if (user.isPrimary()) {
                            badgeView.setText(R.string.settings_badge_owner);
                        } else if (user.isGuest()) {
                            badgeView.setText(R.string.settings_badge_guest);
                        } else {
                            badgeView.setText(R.string.settings_badge_space);
                        }
                        metaView.setText(getString(R.string.settings_user_meta, user.id));

                        if (user.id == 0) {
                            removeBtn.setVisibility(View.GONE);
                        } else {
                            removeBtn.setVisibility(View.VISIBLE);
                            removeBtn.setOnClickListener(v -> confirmRemoveSpace(user));
                        }
                        mSpacesContainer.addView(row);
                    }
                });
    }

    private void showCreateSpaceDialog() {
        int pad = VUiKit.dpToPx(this, 16);
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(pad, pad / 2, pad, 0);

        final EditText nameInput = new EditText(this);
        nameInput.setHint(R.string.settings_space_name_hint);
        container.addView(nameInput);

        final RadioGroup group = new RadioGroup(this);
        group.setOrientation(RadioGroup.VERTICAL);
        final RadioButton standardBtn = new RadioButton(this);
        standardBtn.setText(R.string.settings_space_type_standard);
        standardBtn.setId(View.generateViewId());
        final RadioButton guestBtn = new RadioButton(this);
        guestBtn.setText(R.string.settings_space_type_guest);
        guestBtn.setId(View.generateViewId());
        group.addView(standardBtn);
        group.addView(guestBtn);
        group.check(standardBtn.getId());
        container.addView(group);

        new AlertDialog.Builder(this)
                .setTitle(R.string.settings_add_space)
                .setView(container)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    boolean isGuest = group.getCheckedRadioButtonId() == guestBtn.getId();
                    String rawName = nameInput.getText().toString().trim();
                    final String finalName = TextUtils.isEmpty(rawName)
                            ? getString(isGuest ? R.string.settings_badge_guest : R.string.new_user)
                            : rawName;
                    final int flags = isGuest ? VUserInfo.FLAG_GUEST : VUserInfo.FLAG_ADMIN;
                    VUiKit.defer().when(() -> VUserManager.get().createUser(finalName, flags))
                            .done(created -> {
                                if (created != null) {
                                    setResult(RESULT_OK);
                                    refreshSpaces();
                                    Toast.makeText(this, getString(R.string.settings_space_created, created.name), Toast.LENGTH_SHORT).show();
                                } else {
                                    Toast.makeText(this, R.string.settings_space_create_failed, Toast.LENGTH_SHORT).show();
                                }
                            });
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void confirmRemoveSpace(VUserInfo user) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.settings_space_remove_title)
                .setMessage(getString(R.string.settings_space_remove_msg, user.name))
                .setPositiveButton(android.R.string.ok, (dialog, which) ->
                        VUiKit.defer().when(() -> VUserManager.get().removeUser(user.id))
                                .done(removed -> {
                                    if (Boolean.TRUE.equals(removed)) {
                                        setResult(RESULT_OK);
                                        refreshSpaces();
                                        Toast.makeText(this, R.string.settings_space_removed, Toast.LENGTH_SHORT).show();
                                    }
                                }))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void confirmKillAllApps() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.settings_kill_all)
                .setMessage(R.string.settings_kill_all_confirm)
                .setPositiveButton(android.R.string.ok, (dialog, which) ->
                        VUiKit.defer().when(() -> VirtualCore.get().killAllApps())
                                .done(res -> Toast.makeText(this, R.string.settings_kill_all_done, Toast.LENGTH_SHORT).show()))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void refreshXposedAndInfo() {
        boolean xposedEnabled = mXposedConfig.xposedEnabled();
        mXposedStatusView.setText(xposedEnabled ? R.string.settings_xposed_enabled : R.string.settings_xposed_disabled);
        VUiKit.defer().when(() -> VirtualCore.get().getInstalledAppCount())
                .done(count -> mAppsCountView.setText(getString(R.string.settings_info_apps, count != null ? count : 0)));
    }
}
