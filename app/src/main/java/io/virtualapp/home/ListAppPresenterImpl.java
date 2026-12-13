package io.virtualapp.home;

import android.app.Activity;
import android.content.Intent;

import java.io.File;
import java.util.ArrayList;

import io.virtualapp.home.repo.AppDataSource;
import io.virtualapp.home.repo.AppRepository;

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
			mRepository.getStorageApps(mActivity, from)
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
