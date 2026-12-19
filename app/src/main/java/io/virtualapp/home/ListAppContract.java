package io.virtualapp.home;

import android.net.Uri;
import java.util.List;

import io.virtualapp.abs.BasePresenter;
import io.virtualapp.abs.BaseView;
import io.virtualapp.home.models.AppInfo;
import io.virtualapp.home.storage.StoragePermissionManager;

/**
 * @author Lody
 * @version 1.0
 */
/*package*/ class ListAppContract {
    interface ListAppView extends BaseView<ListAppPresenter> {

        void startLoading();

        void loadFinish(List<AppInfo> infoList);

        default void showStorageError(String message) {}

        default void updateSelectedDirectory(String directoryName) {}

        default void showPermissionRequired(StoragePermissionManager.PermissionStatus status) {}

        default void hidePermissionRequired() {}

        default void updateUseDefaultVisible(boolean visible) {}
    }

    interface ListAppPresenter extends BasePresenter {
        default void reload() {}

        default void scanCustomUri(Uri treeUri, String displayName) {}

        default void clearCustomDirectory() {}
    }
}
