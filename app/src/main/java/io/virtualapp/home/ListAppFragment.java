package io.virtualapp.home;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.OrientationHelper;
import androidx.recyclerview.widget.StaggeredGridLayoutManager;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import io.virtualapp.R;
import io.virtualapp.VCommends;
import io.virtualapp.abs.ui.VFragment;
import io.virtualapp.abs.ui.VUiKit;
import io.virtualapp.home.adapters.CloneAppListAdapter;
import io.virtualapp.home.adapters.decorations.ItemOffsetDecoration;
import io.virtualapp.home.models.AppInfo;
import io.virtualapp.home.models.AppInfoLite;
import io.virtualapp.home.storage.StorageScanManager;
import io.virtualapp.widgets.DragSelectRecyclerView;

/**
 * @author Lody
 */
public class ListAppFragment extends VFragment<ListAppContract.ListAppPresenter> implements ListAppContract.ListAppView {
    private static final String KEY_SELECT_FROM = "key_select_from";
    private static final int REQUEST_CODE_OPEN_DIRECTORY = 1001;

    private DragSelectRecyclerView mRecyclerView;
    private ProgressBar mProgressBar;
    private View mEmptyContainer;
    private TextView mEmptyView;
    private Button mEmptyBrowseButton;
    private Button mInstallButton;
    private CloneAppListAdapter mAdapter;

    private View mStorageHeaderLayout;
    private TextView mSelectedDirText;
    private Button mBrowseButton;
    private Button mRefreshButton;
    private TextView mWarningText;

    public static ListAppFragment newInstance(File selectFrom) {
        Bundle args = new Bundle();
        if (selectFrom != null)
            args.putString(KEY_SELECT_FROM, selectFrom.getPath());
        ListAppFragment fragment = new ListAppFragment();
        fragment.setArguments(args);
        return fragment;
    }

    private File getSelectFrom() {
        Bundle bundle = getArguments();
        if (bundle != null) {
            String selectFrom = bundle.getString(KEY_SELECT_FROM);
            if (selectFrom != null) {
                return new File(selectFrom);
            }
        }
        return null;
    }

    private boolean isStorageTab() {
        return getSelectFrom() != null;
    }

    @Nullable
    @Override
    public View onCreateView(LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_list_app, null);
    }

    @Override
    public void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (mAdapter != null) {
            mAdapter.saveInstanceState(outState);
        }
    }

    @Override
    public void onViewCreated(View view, Bundle savedInstanceState) {
        mRecyclerView = (DragSelectRecyclerView) view.findViewById(R.id.select_app_recycler_view);
        mProgressBar = (ProgressBar) view.findViewById(R.id.select_app_progress_bar);
        mEmptyContainer = view.findViewById(R.id.select_app_empty_container);
        mEmptyView = (TextView) view.findViewById(R.id.select_app_empty_text);
        mEmptyBrowseButton = (Button) view.findViewById(R.id.select_app_empty_browse_btn);
        mInstallButton = (Button) view.findViewById(R.id.select_app_install_btn);
        mInstallButton.setEnabled(false);
        mInstallButton.setText(String.format(Locale.ENGLISH, getResources().getString(R.string.install_d), 0));

        mStorageHeaderLayout = view.findViewById(R.id.storage_header_layout);
        mSelectedDirText = (TextView) view.findViewById(R.id.storage_selected_directory_text);
        mBrowseButton = (Button) view.findViewById(R.id.storage_browse_btn);
        mRefreshButton = (Button) view.findViewById(R.id.storage_refresh_btn);
        mWarningText = (TextView) view.findViewById(R.id.storage_warning_text);

        boolean isStorage = isStorageTab();
        if (isStorage) {
            if (mStorageHeaderLayout != null) {
                mStorageHeaderLayout.setVisibility(View.VISIBLE);
            }
            if (mEmptyView != null) {
                mEmptyView.setText(R.string.no_apk_found);
            }
            if (mEmptyBrowseButton != null) {
                mEmptyBrowseButton.setVisibility(View.VISIBLE);
                mEmptyBrowseButton.setOnClickListener(v -> openFolderPicker());
            }
            if (mBrowseButton != null) {
                mBrowseButton.setOnClickListener(v -> openFolderPicker());
            }
            if (mRefreshButton != null) {
                mRefreshButton.setOnClickListener(v -> {
                    if (mPresenter != null) {
                        mPresenter.reload();
                    }
                });
            }
            String currentName = StorageScanManager.getCustomDirectoryName(getContext());
            updateSelectedDirectory(currentName != null && !currentName.isEmpty() ? currentName : getString(R.string.default_storage_locations));
        } else {
            if (mStorageHeaderLayout != null) {
                mStorageHeaderLayout.setVisibility(View.GONE);
            }
            if (mEmptyView != null) {
                mEmptyView.setText(R.string.no_apps_found);
            }
            if (mEmptyBrowseButton != null) {
                mEmptyBrowseButton.setVisibility(View.GONE);
            }
        }

        mRecyclerView.setLayoutManager(new StaggeredGridLayoutManager(3, OrientationHelper.VERTICAL));
        mRecyclerView.addItemDecoration(new ItemOffsetDecoration(VUiKit.dpToPx(getContext(), 2)));
        mAdapter = new CloneAppListAdapter(getActivity());
        mRecyclerView.setAdapter(mAdapter);
        mAdapter.setOnItemClickListener(new CloneAppListAdapter.ItemEventListener() {
            @Override
            public void onItemClick(AppInfo info, int position) {
                if (info != null && info.isCorrupted) {
                    String reason = info.errorReason != null ? info.errorReason : "Invalid APK";
                    Toast.makeText(getContext(), String.format(getString(R.string.corrupted_apk_toast), reason), Toast.LENGTH_SHORT).show();
                    return;
                }
                int count = mAdapter.getSelectedCount();
                if (!mAdapter.isIndexSelected(position)) {
                    if (count >= 9) {
                        Toast.makeText(getContext(), R.string.install_too_much_once_time, Toast.LENGTH_SHORT).show();
                        return;
                    }
                }
                mAdapter.toggleSelected(position);
            }

            @Override
            public boolean isSelectable(int position) {
                if (mAdapter == null) {
                    return false;
                }
                AppInfo info = mAdapter.getItem(position);
                if (info == null || info.isCorrupted) {
                    return false;
                }
                return mAdapter.isIndexSelected(position) || mAdapter.getSelectedCount() < 9;
            }
        });
        mAdapter.setSelectionListener(count -> {
            mInstallButton.setEnabled(count > 0);
            mInstallButton.setText(String.format(Locale.ENGLISH, getResources().getString(R.string.install_d), count));
        });
        mInstallButton.setOnClickListener(v -> {
            Activity activity = getActivity();
            if (activity == null || mAdapter == null) {
                return;
            }
            Integer[] selectedIndices = mAdapter.getSelectedIndices();
            ArrayList<AppInfoLite> dataList = new ArrayList<AppInfoLite>(selectedIndices.length);
            for (int index : selectedIndices) {
                AppInfo info = mAdapter.getItem(index);
                if (info != null && !info.isCorrupted) {
                    String installPath = (info.stagedPath != null && new File(info.stagedPath).exists())
                            ? info.stagedPath
                            : info.path;
                    dataList.add(new AppInfoLite(info.packageName, installPath, info.fastOpen, info.uri));
                }
            }
            Intent data = new Intent();
            data.putParcelableArrayListExtra(VCommends.EXTRA_APP_INFO_LIST, dataList);
            activity.setResult(Activity.RESULT_OK, data);
            activity.finish();
        });
        if (getActivity() != null) {
            new ListAppPresenterImpl(getActivity(), this, getSelectFrom()).start();
        }
    }

    private void openFolderPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQUEST_CODE_OPEN_DIRECTORY);
        } catch (Throwable e) {
            Toast.makeText(getContext(), "Cannot open folder picker: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_CODE_OPEN_DIRECTORY && resultCode == Activity.RESULT_OK && data != null) {
            Uri treeUri = data.getData();
            if (treeUri != null && getActivity() != null) {
                StorageScanManager.persistUriPermission(getActivity(), treeUri, data);
                String displayName = StorageScanManager.resolveDirectoryDisplayName(getActivity(), treeUri);
                StorageScanManager.setCustomDirectory(getActivity(), treeUri, displayName);
                updateSelectedDirectory(displayName);
                if (mPresenter != null) {
                    mPresenter.scanCustomUri(treeUri, displayName);
                }
            }
        }
    }

    @Override
    public void updateSelectedDirectory(String directoryName) {
        if (mSelectedDirText != null) {
            String label = directoryName != null && !directoryName.trim().isEmpty()
                    ? directoryName
                    : getString(R.string.default_storage_locations);
            mSelectedDirText.setText(getString(R.string.folder_label, label));
        }
    }

    @Override
    public void showStorageError(String message) {
        if (mWarningText != null) {
            if (message != null && !message.trim().isEmpty()) {
                mWarningText.setVisibility(View.VISIBLE);
                mWarningText.setText(message);
            } else {
                mWarningText.setVisibility(View.GONE);
            }
        }
    }

    @Override
    public void startLoading() {
        if (mProgressBar != null) {
            mProgressBar.setVisibility(View.VISIBLE);
        }
        if (mRecyclerView != null) {
            mRecyclerView.setVisibility(View.GONE);
        }
        if (mEmptyContainer != null) {
            mEmptyContainer.setVisibility(View.GONE);
        } else if (mEmptyView != null) {
            mEmptyView.setVisibility(View.GONE);
        }
    }

    @Override
    public void loadFinish(List<AppInfo> infoList) {
        if (!isAdded() || mAdapter == null || mRecyclerView == null || mProgressBar == null) {
            return;
        }
        mProgressBar.setVisibility(View.GONE);
        if (infoList == null || infoList.isEmpty()) {
            mRecyclerView.setVisibility(View.GONE);
            if (mEmptyContainer != null) {
                mEmptyContainer.setVisibility(View.VISIBLE);
            } else if (mEmptyView != null) {
                mEmptyView.setVisibility(View.VISIBLE);
            }
        } else {
            mRecyclerView.setVisibility(View.VISIBLE);
            if (mEmptyContainer != null) {
                mEmptyContainer.setVisibility(View.GONE);
            } else if (mEmptyView != null) {
                mEmptyView.setVisibility(View.GONE);
            }
        }
        mAdapter.setList(infoList != null ? infoList : new ArrayList<>());
        if (infoList != null && !infoList.isEmpty()) {
            mRecyclerView.setDragSelectActive(false, 0);
        }
        mInstallButton.setEnabled(false);
        mInstallButton.setText(String.format(Locale.ENGLISH, getResources().getString(R.string.install_d), 0));
    }

    @Override
    public void setPresenter(ListAppContract.ListAppPresenter presenter) {
        this.mPresenter = presenter;
    }

}
