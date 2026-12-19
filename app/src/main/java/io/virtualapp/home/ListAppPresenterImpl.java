package io.virtualapp.home;

import android.app.Activity;
import android.content.Context;
import android.net.Uri;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;

import io.virtualapp.R;
import io.virtualapp.home.repo.AppDataSource;
import io.virtualapp.home.repo.AppRepository;
import io.virtualapp.home.storage.StoragePermissionManager;
import io.virtualapp.home.storage.StorageScanManager;

/**
 * @author Lody
 */
class ListAppPresenterImpl implements ListAppContract.ListAppPresenter {

    private final Activity mActivity;
    private final ListAppContract.ListAppView mView;
    private final AppDataSource mRepository;

    private final File from;

    ListAppPresenterImpl(Activity activity, ListAppContract.ListAppView view, File fromWhere) {
        mActivity = activity;
        mView = view;
        mRepository = new AppRepository(activity);
        mView.setPresenter(this);
        this.from = fromWhere;
    }

    @Override
    public void start() {
        mView.setPresenter(this);
        mView.startLoading();
        if (from == null) {
            mRepository.getInstalledApps(mActivity)
                    .done(mView::loadFinish)
                    .fail(err -> {
                        if (err != null) {
                            err.printStackTrace();
                        }
                        mView.loadFinish(new ArrayList<>());
                    });
        } else {
            loadStorageApps(null, null, null);
        }
    }

    @Override
    public void reload() {
        if (from != null) {
            mView.startLoading();
            loadStorageApps(null, null, null);
        } else {
            start();
        }
    }

    @Override
    public void scanCustomUri(Uri treeUri, String displayName) {
        if (from != null) {
            mView.startLoading();
            loadStorageApps(treeUri, displayName, null);
        }
    }

    @Override
    public void clearCustomDirectory() {
        if (from != null) {
            Context ctx = resolveContext();
            StorageScanManager.clearCustomDirectory(ctx);
            mView.updateUseDefaultVisible(false);
            String defaultLabel = ctx != null ? ctx.getString(R.string.default_storage_locations) : "Default Locations";
            mView.updateSelectedDirectory(defaultLabel);
            mView.showStorageError(null);
            reload();
        }
    }

    private Context resolveContext() {
        if (mActivity != null) {
            return mActivity;
        }
        return mView != null ? mView.getContext() : null;
    }

    private void loadStorageApps(Uri specificUri, String specificName, String pendingWarning) {
        Context ctx = resolveContext();
        String revokedWarning = pendingWarning;

        Uri treeUri = specificUri;
        if (treeUri == null) {
            treeUri = StorageScanManager.getCustomDirectoryUri(ctx);
            if (treeUri == null && StorageScanManager.hasSavedCustomDirectory(ctx)) {
                StorageScanManager.clearCustomDirectory(ctx);
                if (revokedWarning == null && ctx != null) {
                    revokedWarning = ctx.getString(R.string.permission_revoked);
                }
            }
        }

        String defaultDirName = ctx != null ? ctx.getString(R.string.default_storage_locations) : "Default Locations";
        String dirName;
        if (treeUri != null) {
            dirName = specificName != null ? specificName : StorageScanManager.getCustomDirectoryName(ctx);
            if (dirName == null || dirName.trim().isEmpty()) {
                dirName = defaultDirName;
            }
        } else {
            dirName = defaultDirName;
        }

        mView.updateSelectedDirectory(dirName);
        mView.updateUseDefaultVisible(treeUri != null);

        final Uri finalTreeUri = treeUri;
        final String finalRevokedWarning = revokedWarning;

        if (mRepository instanceof AppRepository) {
            ((AppRepository) mRepository).getStorageScanResult(ctx, from, finalTreeUri)
                    .done(scanResult -> handleScanResult(ctx, scanResult, defaultDirName, finalRevokedWarning))
                    .fail(err -> {
                        if (err != null) {
                            err.printStackTrace();
                            mView.showStorageError(err.getMessage());
                        }
                        mView.hidePermissionRequired();
                        mView.loadFinish(new ArrayList<>());
                    });
        } else {
            mRepository.getStorageApps(ctx, from)
                    .done(infoList -> {
                        mView.hidePermissionRequired();
                        mView.loadFinish(infoList);
                    })
                    .fail(err -> {
                        if (err != null) {
                            err.printStackTrace();
                        }
                        mView.hidePermissionRequired();
                        mView.loadFinish(new ArrayList<>());
                    });
        }
    }

    private void handleScanResult(
            Context ctx,
            StorageScanManager.ScanResult scanResult,
            String defaultDirName,
            String pendingRevokedWarning) {
        if (scanResult == null) {
            mView.hidePermissionRequired();
            mView.loadFinish(Collections.emptyList());
            return;
        }

        if (scanResult.usedCustomDirectory && scanResult.customDirectoryRevoked) {
            StorageScanManager.clearCustomDirectory(ctx);
            mView.updateSelectedDirectory(defaultDirName);
            mView.updateUseDefaultVisible(false);
            if (StoragePermissionManager.hasPrimaryStoragePermission(ctx)) {
                loadStorageApps(null, null, scanResult.errorMessage);
                return;
            }
            mView.showPermissionRequired(scanResult.permissionStatus);
            mView.showStorageError(scanResult.errorMessage);
            mView.loadFinish(Collections.emptyList());
            return;
        }

        if (!scanResult.usedCustomDirectory && !scanResult.permissionGranted) {
            mView.showPermissionRequired(scanResult.permissionStatus);
            mView.showStorageError(pendingRevokedWarning);
            mView.loadFinish(Collections.emptyList());
            return;
        }

        mView.hidePermissionRequired();
        mView.loadFinish(scanResult.apps);

        if (scanResult.errorMessage != null && !scanResult.errorMessage.trim().isEmpty()) {
            mView.showStorageError(scanResult.errorMessage);
        } else if (pendingRevokedWarning != null && !pendingRevokedWarning.trim().isEmpty()) {
            mView.showStorageError(pendingRevokedWarning);
        } else if (scanResult.apps.isEmpty() && !scanResult.inaccessibleDirectories.isEmpty()) {
            String msg = ctx != null
                    ? ctx.getString(R.string.storage_partial_scan_warning, scanResult.inaccessibleDirectories.size())
                    : "Some primary storage folders were unreadable.";
            mView.showStorageError(msg);
        } else {
            mView.showStorageError(null);
        }
    }
}
