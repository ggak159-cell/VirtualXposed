package io.virtualapp.home;

import android.app.Activity;
import android.content.Context;
import android.net.Uri;
import android.os.Build;

import java.io.File;
import java.util.ArrayList;

import io.virtualapp.R;
import io.virtualapp.home.repo.AppDataSource;
import io.virtualapp.home.repo.AppRepository;
import io.virtualapp.home.storage.StorageScanManager;

/**
 * @author Lody
 */
class ListAppPresenterImpl implements ListAppContract.ListAppPresenter {

	private Activity mActivity;
	private ListAppContract.ListAppView mView;
	private AppDataSource mRepository;

	private File from;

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
			loadStorageApps(null, null);
		}
	}

	@Override
	public void reload() {
		if (from != null) {
			mView.startLoading();
			loadStorageApps(null, null);
		} else {
			start();
		}
	}

	@Override
	public void scanCustomUri(Uri treeUri, String displayName) {
		if (from != null) {
			mView.startLoading();
			loadStorageApps(treeUri, displayName);
		}
	}

	private void loadStorageApps(Uri specificUri, String specificName) {
		Context ctx = mActivity != null ? mActivity : (mView != null ? mView.getContext() : null);
		Uri treeUri = specificUri != null ? specificUri : StorageScanManager.getCustomDirectoryUri(ctx);
		String dirName = specificName != null ? specificName : StorageScanManager.getCustomDirectoryName(ctx);
		if (dirName == null || dirName.trim().isEmpty()) {
			dirName = ctx != null ? ctx.getString(R.string.default_storage_locations) : "Default Locations";
		}
		mView.updateSelectedDirectory(dirName);

		if (mRepository instanceof AppRepository) {
			((AppRepository) mRepository).getStorageApps(ctx, from, treeUri)
					.done(infoList -> {
						mView.loadFinish(infoList);
						if ((infoList == null || infoList.isEmpty()) && treeUri == null && Build.VERSION.SDK_INT >= 33) {
							mView.showStorageError(ctx != null ? ctx.getString(R.string.permission_storage_restricted) : "Storage access is restricted.");
						} else {
							mView.showStorageError(null);
						}
					})
					.fail(err -> {
						if (err != null) {
							err.printStackTrace();
							mView.showStorageError(err.getMessage());
						}
						mView.loadFinish(new ArrayList<>());
					});
		} else {
			mRepository.getStorageApps(ctx, from)
					.done(mView::loadFinish)
					.fail(err -> {
						if (err != null) {
							err.printStackTrace();
						}
						mView.loadFinish(new ArrayList<>());
					});
		}
	}
}
