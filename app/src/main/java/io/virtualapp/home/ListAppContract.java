package io.virtualapp.home;

import android.net.Uri;
import java.util.List;

import io.virtualapp.abs.BasePresenter;
import io.virtualapp.abs.BaseView;
import io.virtualapp.home.models.AppInfo;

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
    }

    interface ListAppPresenter extends BasePresenter {
        default void reload() {}

        default void scanCustomUri(Uri treeUri, String displayName) {}
    }
}
