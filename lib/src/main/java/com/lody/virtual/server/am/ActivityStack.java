package com.lody.virtual.server.am;

import android.app.ActivityOptions;
import android.app.ActivityManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.Resources;
import android.content.res.TypedArray;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.os.RemoteException;
import android.util.SparseArray;

import com.lody.virtual.client.core.VirtualCore;
import com.lody.virtual.client.env.VirtualRuntime;
import com.lody.virtual.client.stub.VASettings;
import com.lody.virtual.helper.Diagnostics;
import com.lody.virtual.helper.SubsystemState;
import com.lody.virtual.helper.SubsystemState.Subsystem;
import com.lody.virtual.helper.compat.ActivityManagerCompat;
import com.lody.virtual.helper.utils.ArrayUtils;
import com.lody.virtual.helper.utils.ClassUtils;
import com.lody.virtual.helper.utils.ComponentUtils;
import com.lody.virtual.helper.utils.Reflect;
import com.lody.virtual.helper.utils.VLog;
import com.lody.virtual.remote.AppTaskInfo;
import com.lody.virtual.remote.StubActivityRecord;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.ListIterator;

import mirror.RefMethod;
import mirror.android.app.ActivityManagerNative;
import mirror.android.app.ActivityTaskManager;
import mirror.android.app.ActivityThread;
import mirror.android.app.IActivityManager;
import mirror.android.app.IActivityTaskManager;
import mirror.android.app.IApplicationThread;
import mirror.com.android.internal.R_Hide;

import static android.content.pm.ActivityInfo.LAUNCH_SINGLE_INSTANCE;
import static android.content.pm.ActivityInfo.LAUNCH_SINGLE_TASK;
import static android.content.pm.ActivityInfo.LAUNCH_SINGLE_TOP;

/**
 * @author Lody
 */

/* package */ class ActivityStack {

    private final ActivityManager mAM;
    private final VActivityManagerService mService;

    /**
     * [Key] = TaskId [Value] = TaskRecord
     */
    private final SparseArray<TaskRecord> mHistory = new SparseArray<>();


    ActivityStack(VActivityManagerService mService) {
        this.mService = mService;
        Context context = VirtualCore.get().getContext();
        mAM = context != null ? (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE) : null;
    }

    private static void removeFlags(Intent intent, int flags) {
        intent.setFlags(intent.getFlags() & ~flags);
    }

    private static boolean containFlags(Intent intent, int flags) {
        return (intent.getFlags() & flags) != 0;
    }

    private static ActivityRecord topActivityInTask(TaskRecord task) {
        synchronized (task.activities) {
            for (int size = task.activities.size() - 1; size >= 0; size--) {
                ActivityRecord r = task.activities.get(size);
                if (!r.marked) {
                    return r;
                }
            }
            return null;
        }
    }


    private void deliverNewIntentLocked(ActivityRecord sourceRecord, ActivityRecord targetRecord, Intent intent) {
        if (targetRecord == null || targetRecord.process == null) {
            return;
        }
        String creator = sourceRecord != null ? sourceRecord.component.getPackageName() : "android";
        if (targetRecord.process.client == null) {
            mService.handleClientDead(targetRecord.process, null);
            return;
        }
        try {
            targetRecord.process.client.scheduleNewIntent(creator, targetRecord.token, intent);
        } catch (RemoteException e) {
            mService.handleClientDead(targetRecord.process, e);
        } catch (NullPointerException npe) {
            npe.printStackTrace();
        }
    }

    private TaskRecord findTaskByAffinityLocked(int userId, String affinity) {
        for (int i = 0; i < this.mHistory.size(); i++) {
            TaskRecord r = this.mHistory.valueAt(i);
            if (userId == r.userId && affinity.equals(r.affinity)) {
                return r;
            }
        }
        return null;
    }

    private TaskRecord findTaskByIntentLocked(int userId, Intent intent) {
        ComponentName targetComp = intent != null ? intent.getComponent() : null;
        if (targetComp == null) {
            return null;
        }
        for (int i = 0; i < this.mHistory.size(); i++) {
            TaskRecord r = this.mHistory.valueAt(i);
            if (userId == r.userId && r.taskRoot != null && targetComp.equals(r.taskRoot.getComponent())) {
                return r;
            }
        }
        return null;
    }

    private ActivityRecord findActivityByToken(int userId, IBinder token) {
        ActivityRecord target = null;
        if (token != null) {
            for (int i = 0; i < this.mHistory.size(); i++) {
                TaskRecord task = this.mHistory.valueAt(i);
                if (task.userId != userId) {
                    continue;
                }
                synchronized (task.activities) {
                    for (ActivityRecord r : task.activities) {
                        if (r.token == token) {
                            target = r;
                        }
                    }
                }
            }
        }
        return target;
    }

    private boolean markTaskByClearTarget(TaskRecord task, ClearTarget clearTarget, ComponentName component) {
        boolean marked = false;
        synchronized (task.activities) {
            switch (clearTarget) {
                case TASK: {
                    for (ActivityRecord r : task.activities) {
                        r.marked = true;
                        marked = true;
                    }
                }
                break;
                case SPEC_ACTIVITY: {
                    for (ActivityRecord r : task.activities) {
                        if (r.component.equals(component)) {
                            r.marked = true;
                            marked = true;
                        }
                    }
                }
                break;
                case TOP: {
                    int N = task.activities.size();
                    while (N-- > 0) {
                        ActivityRecord r = task.activities.get(N);
                        if (r.component.equals(component)) {
                            marked = true;
                            break;
                        }
                    }
                    if (marked) {
                        while (N++ < task.activities.size() - 1) {
                            task.activities.get(N).marked = true;
                        }
                    }
                }
                break;
            }
        }
        return marked;
    }

    /**
     * App started in VA may be removed in OverView screen, then AMS.removeTask
     * will be invoked, all data struct about the task in AMS are released,
     * while the client's process is still alive. So remove related data in VA
     * as well. A new TaskRecord will be recreated in `onActivityCreated`
     */
    private void optimizeTasksLocked() {
        if (mAM == null) {
            return;
        }
        try {
            // noinspection deprecation
            ArrayList<ActivityManager.RecentTaskInfo> recentTask = new ArrayList<>(mAM.getRecentTasks(Integer.MAX_VALUE,
                    ActivityManager.RECENT_WITH_EXCLUDED | ActivityManager.RECENT_IGNORE_UNAVAILABLE));
            int N = mHistory.size();
            while (N-- > 0) {
                TaskRecord task = mHistory.valueAt(N);
                ListIterator<ActivityManager.RecentTaskInfo> iterator = recentTask.listIterator();
                boolean taskAlive = false;
                while (iterator.hasNext()) {
                    ActivityManager.RecentTaskInfo info = iterator.next();
                    if (info.id == task.taskId) {
                        taskAlive = true;
                        iterator.remove();
                        break;
                    }
                }
                if (!taskAlive) {
                    mHistory.removeAt(N);
                }
            }
        } catch (Throwable e) {
            e.printStackTrace();
        }
    }


    int startActivitiesLocked(int userId, Intent[] intents, ActivityInfo[] infos, String[] resolvedTypes, IBinder token, Bundle options) {
        if (intents == null || infos == null || intents.length == 0 || infos.length != intents.length) {
            Diagnostics.record(Diagnostics.LAUNCH_ACTIVITY_NOT_FOUND, "ActivityStack",
                    "Empty or mismatched intents in startActivitiesLocked", (String) null);
            return ActivityManagerCompat.START_INTENT_NOT_RESOLVED;
        }
        optimizeTasksLocked();
        ReuseTarget reuseTarget = ReuseTarget.CURRENT;
        Intent intent = intents[0];
        ActivityInfo info = infos[0];
        ActivityRecord resultTo = findActivityByToken(userId, token);
        if (resultTo != null && resultTo.launchMode == LAUNCH_SINGLE_INSTANCE) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        if (containFlags(intent, Intent.FLAG_ACTIVITY_CLEAR_TOP)) {
            removeFlags(intent, Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        }
        if (containFlags(intent, Intent.FLAG_ACTIVITY_CLEAR_TASK) && !containFlags(intent, Intent.FLAG_ACTIVITY_NEW_TASK)) {
            removeFlags(intent, Intent.FLAG_ACTIVITY_CLEAR_TASK);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            switch (info.documentLaunchMode) {
                case ActivityInfo.DOCUMENT_LAUNCH_INTO_EXISTING:
                    reuseTarget = ReuseTarget.DOCUMENT;
                    break;
                case ActivityInfo.DOCUMENT_LAUNCH_ALWAYS:
                    reuseTarget = ReuseTarget.MULTIPLE;
                    break;
            }
        }
        if (containFlags(intent, Intent.FLAG_ACTIVITY_NEW_TASK)) {
            reuseTarget = containFlags(intent, Intent.FLAG_ACTIVITY_MULTIPLE_TASK) ? ReuseTarget.MULTIPLE : ReuseTarget.AFFINITY;
        } else if (info.launchMode == LAUNCH_SINGLE_TASK) {
            reuseTarget = containFlags(intent, Intent.FLAG_ACTIVITY_MULTIPLE_TASK) ? ReuseTarget.MULTIPLE : ReuseTarget.AFFINITY;
        }
        if (resultTo == null && reuseTarget == ReuseTarget.CURRENT) {
            reuseTarget = ReuseTarget.AFFINITY;
        }
        String affinity = ComponentUtils.getTaskAffinity(info);
        TaskRecord reuseTask = null;
        if (reuseTarget == ReuseTarget.AFFINITY) {
            reuseTask = findTaskByAffinityLocked(userId, affinity);
        } else if (reuseTarget == ReuseTarget.CURRENT && resultTo != null) {
            reuseTask = resultTo.task;
        } else if (reuseTarget == ReuseTarget.DOCUMENT) {
            reuseTask = findTaskByIntentLocked(userId, intent);
        }
        Intent[] destIntents = startActivitiesProcess(userId, intents, infos, resultTo);
        for (int i = 0; i < destIntents.length; i++) {
            if (destIntents[i] == null) {
                Diagnostics.record(Diagnostics.VIRTUAL_PROCESS_START_FAILED, "ActivityStack",
                        "Failed to start virtual process for activity index " + i + " (" + infos[i].packageName + ")", (String) null);
                return ActivityManagerCompat.START_ABORTED;
            }
        }
        Bundle finalOptions = withBackgroundLaunchAllowedOptions(options);
        if (reuseTask == null) {
            return realStartActivitiesLocked(null, destIntents, resolvedTypes, finalOptions);
        } else {
            ActivityRecord top = topActivityInTask(reuseTask);
            if (top != null) {
                return realStartActivitiesLocked(top.token, destIntents, resolvedTypes, finalOptions);
            } else {
                return realStartActivitiesLocked(null, destIntents, resolvedTypes, finalOptions);
            }
        }
    }

    private Intent[] startActivitiesProcess(int userId, Intent[] intents, ActivityInfo[] infos, ActivityRecord resultTo) {
        Intent[] destIntents = new Intent[intents.length];
        for (int i = 0; i < intents.length; i++) {
            destIntents[i] = startActivityProcess(userId, resultTo, intents[i], infos[i]);
        }
        return destIntents;
    }


    Bundle prepareStartActivityLocked(int userId, Intent intent, ActivityInfo info, IBinder resultTo, Bundle options,
                                      String resultWho, int requestCode) {
        return startActivityInternalLocked(userId, intent, info, resultTo, options, resultWho, requestCode, true);
    }

    int startActivityLocked(int userId, Intent intent, ActivityInfo info, IBinder resultTo, Bundle options,
                            String resultWho, int requestCode) {
        Bundle res = startActivityInternalLocked(userId, intent, info, resultTo, options, resultWho, requestCode, false);
        return res.getInt("result", 0);
    }

    private Bundle startActivityInternalLocked(int userId, Intent intent, ActivityInfo info, IBinder resultTo, Bundle options,
                                               String resultWho, int requestCode, boolean returnStubIntentForNewTask) {
        Bundle resultBundle = new Bundle();
        if (intent == null || info == null) {
            SubsystemState.markFailed(Subsystem.ACTIVITY_LAUNCH, "ActivityStack",
                    "Missing intent or ActivityInfo in startActivityInternalLocked");
            Diagnostics.record(Diagnostics.LAUNCH_ACTIVITY_NOT_FOUND, "ActivityStack",
                    "Missing intent or ActivityInfo in startActivityInternalLocked", (String) null);
            Diagnostics.writeErrorToBundle(resultBundle, Diagnostics.LAUNCH_ACTIVITY_NOT_FOUND,
                    "Target activity metadata could not be resolved.");
            resultBundle.putInt("result", ActivityManagerCompat.START_INTENT_NOT_RESOLVED);
            return resultBundle;
        }
        optimizeTasksLocked();

        Intent destIntent;
        ActivityRecord sourceRecord = findActivityByToken(userId, resultTo);
        TaskRecord sourceTask = sourceRecord != null ? sourceRecord.task : null;

        ReuseTarget reuseTarget = ReuseTarget.CURRENT;
        ClearTarget clearTarget = ClearTarget.NOTHING;
        boolean clearTop = containFlags(intent, Intent.FLAG_ACTIVITY_CLEAR_TOP);
        boolean clearTask = containFlags(intent, Intent.FLAG_ACTIVITY_CLEAR_TASK);

        if (intent.getComponent() == null) {
            intent.setComponent(new ComponentName(info.packageName, info.name));
        }
        if (sourceRecord != null && sourceRecord.launchMode == LAUNCH_SINGLE_INSTANCE) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        if (clearTop) {
            removeFlags(intent, Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
            clearTarget = ClearTarget.TOP;
        }
        if (clearTask) {
            if (containFlags(intent, Intent.FLAG_ACTIVITY_NEW_TASK)) {
                clearTarget = ClearTarget.TASK;
            } else {
                removeFlags(intent, Intent.FLAG_ACTIVITY_CLEAR_TASK);
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            switch (info.documentLaunchMode) {
                case ActivityInfo.DOCUMENT_LAUNCH_INTO_EXISTING:
                    clearTarget = ClearTarget.TASK;
                    reuseTarget = ReuseTarget.DOCUMENT;
                    break;
                case ActivityInfo.DOCUMENT_LAUNCH_ALWAYS:
                    reuseTarget = ReuseTarget.MULTIPLE;
                    break;
            }
        }
        boolean singleTop = false;

        switch (info.launchMode) {
            case LAUNCH_SINGLE_TOP: {
                singleTop = true;
                if (containFlags(intent, Intent.FLAG_ACTIVITY_NEW_TASK)) {
                    reuseTarget = containFlags(intent, Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                            ? ReuseTarget.MULTIPLE
                            : ReuseTarget.AFFINITY;
                }
            }
            break;
            case LAUNCH_SINGLE_TASK: {
                clearTop = false;
                clearTarget = ClearTarget.TOP;
                reuseTarget = containFlags(intent, Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                        ? ReuseTarget.MULTIPLE
                        : ReuseTarget.AFFINITY;
            }
            break;
            case LAUNCH_SINGLE_INSTANCE: {
                clearTop = false;
                clearTarget = ClearTarget.TOP;
                reuseTarget = ReuseTarget.AFFINITY;
            }
            break;
            default: {
                if (containFlags(intent, Intent.FLAG_ACTIVITY_SINGLE_TOP)) {
                    singleTop = true;
                }
            }
            break;
        }
        if (clearTarget == ClearTarget.NOTHING) {
            if (containFlags(intent, Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)) {
                clearTarget = ClearTarget.SPEC_ACTIVITY;
            }
        }
        if (sourceTask == null && reuseTarget == ReuseTarget.CURRENT) {
            reuseTarget = ReuseTarget.AFFINITY;
        }

        String affinity = ComponentUtils.getTaskAffinity(info);
        TaskRecord reuseTask = null;
        switch (reuseTarget) {
            case AFFINITY:
                reuseTask = findTaskByAffinityLocked(userId, affinity);
                break;
            case DOCUMENT:
                reuseTask = findTaskByIntentLocked(userId, intent);
                break;
            case CURRENT:
                reuseTask = sourceTask;
                break;
            default:
                break;
        }

        if (reuseTask != null && topActivityInTask(reuseTask) == null) {
            reuseTask = null;
        }

        boolean taskMarked = false;
        if (reuseTask == null) {
            Intent newTaskStub = prepareNewTaskStubIntentLocked(userId, intent, info);
            if (newTaskStub == null) {
                Diagnostics.DiagnosticRecord rec = Diagnostics.getLastErrorForPackage(info.packageName);
                String code = (rec != null && rec.code != null) ? rec.code : Diagnostics.VIRTUAL_PROCESS_START_FAILED;
                String msg = rec != null ? rec.toString() : ("Failed to initialize virtual process for " + info.packageName);
                SubsystemState.markFailed(Subsystem.ACTIVITY_LAUNCH, "ActivityStack", msg);
                Diagnostics.writeErrorToBundle(resultBundle, code, msg);
                mService.reportLaunchDiagnostic(info.packageName, userId, code, msg);
                resultBundle.putInt("result", ActivityManagerCompat.START_ABORTED);
                return resultBundle;
            }
            if (returnStubIntentForNewTask) {
                SubsystemState.markInitialized(Subsystem.ACTIVITY_LAUNCH, "ActivityStack",
                        "Prepared stub activity intent for " + info.packageName);
                Diagnostics.recordLaunchStage(info.packageName, userId,
                        Diagnostics.LaunchStage.STUB_ACTIVITY_LAUNCH, "ActivityStack",
                        newTaskStub.getComponent() != null ? newTaskStub.getComponent().getClassName() : "StubActivity");
                resultBundle.putParcelable("stubIntent", newTaskStub);
                resultBundle.putInt("result", 0);
                return resultBundle;
            }
            int startRes = startStubIntentFromServer(newTaskStub, options);
            if (startRes < 0) {
                Diagnostics.DiagnosticRecord rec = Diagnostics.getLastErrorForPackage(info.packageName);
                String msg = rec != null ? rec.toString() : "Host refused stub activity start from server process.";
                SubsystemState.markFailed(Subsystem.ACTIVITY_LAUNCH, "ActivityStack", msg);
                Diagnostics.recordLaunchStage(info.packageName, userId, Diagnostics.LaunchStage.LAUNCH_FAILED, "ActivityStack", msg);
                Diagnostics.writeErrorToBundle(resultBundle, Diagnostics.STUB_ACTIVITY_FAILED, msg);
                mService.reportLaunchDiagnostic(info.packageName, userId, Diagnostics.STUB_ACTIVITY_FAILED, msg);
                resultBundle.putParcelable("stubIntent", newTaskStub);
            } else {
                SubsystemState.markInitialized(Subsystem.ACTIVITY_LAUNCH, "ActivityStack",
                        "Started stub activity from server for " + info.packageName);
                Diagnostics.recordLaunchStage(info.packageName, userId,
                        Diagnostics.LaunchStage.STUB_ACTIVITY_LAUNCH, "ActivityStack",
                        "Server started stub activity");
            }
            resultBundle.putInt("result", startRes);
            return resultBundle;
        } else {
            boolean delivered = false;
            if (mAM != null) {
                try {
                    mAM.moveTaskToFront(reuseTask.taskId, 0);
                } catch (Throwable e) {
                    Diagnostics.record(Diagnostics.STUB_ACTIVITY_FAILED, "ActivityStack",
                            "moveTaskToFront failed for taskId=" + reuseTask.taskId, e);
                }
            }
            boolean startTaskToFront = !clearTask && !clearTop && ComponentUtils.isSameIntent(intent, reuseTask.taskRoot);

            if (clearTarget.deliverIntent || singleTop) {
                taskMarked = markTaskByClearTarget(reuseTask, clearTarget, intent.getComponent());
                ActivityRecord topRecord = topActivityInTask(reuseTask);
                if (clearTop && !singleTop && topRecord != null && taskMarked) {
                    topRecord.marked = true;
                }
                // Target activity is on top
                if (topRecord != null && !topRecord.marked && topRecord.component.equals(intent.getComponent())) {
                    deliverNewIntentLocked(sourceRecord, topRecord, intent);
                    delivered = true;
                }
            }
            if (taskMarked) {
                synchronized (mHistory) {
                    scheduleFinishMarkedActivityLocked();
                }
            }
            if (startTaskToFront || delivered) {
                SubsystemState.markInitialized(Subsystem.ACTIVITY_LAUNCH, "ActivityStack",
                        "Moved task / delivered NewIntent for " + info.packageName);
                resultBundle.putBoolean("movedToFront", true);
                resultBundle.putInt("result", ActivityManagerCompat.START_TASK_TO_FRONT);
                return resultBundle;
            }
            destIntent = startActivityProcess(userId, sourceRecord, intent, info);
            if (destIntent == null) {
                Diagnostics.DiagnosticRecord rec = Diagnostics.getLastErrorForPackage(info.packageName);
                String code = (rec != null && rec.code != null) ? rec.code : Diagnostics.VIRTUAL_PROCESS_START_FAILED;
                String msg = rec != null ? rec.toString() : ("Failed to initialize virtual process for " + info.packageName);
                SubsystemState.markFailed(Subsystem.ACTIVITY_LAUNCH, "ActivityStack", msg);
                Diagnostics.writeErrorToBundle(resultBundle, code, msg);
                mService.reportLaunchDiagnostic(info.packageName, userId, code, msg);
                resultBundle.putInt("result", ActivityManagerCompat.START_ABORTED);
                return resultBundle;
            }
            boolean started = startActivityFromSourceTask(reuseTask, destIntent, info, resultWho, requestCode, options);
            if (!started) {
                Intent fallbackStub = prepareNewTaskStubIntentLocked(userId, intent, info);
                if (fallbackStub == null) {
                    Diagnostics.DiagnosticRecord rec = Diagnostics.getLastErrorForPackage(info.packageName);
                    String code = (rec != null && rec.code != null) ? rec.code : Diagnostics.VIRTUAL_PROCESS_START_FAILED;
                    String msg = rec != null ? rec.toString() : ("Failed to start fallback stub for " + info.packageName);
                    SubsystemState.markFailed(Subsystem.ACTIVITY_LAUNCH, "ActivityStack", msg);
                    Diagnostics.writeErrorToBundle(resultBundle, code, msg);
                    mService.reportLaunchDiagnostic(info.packageName, userId, code, msg);
                    resultBundle.putInt("result", ActivityManagerCompat.START_ABORTED);
                    return resultBundle;
                }
                if (returnStubIntentForNewTask) {
                    SubsystemState.markInitialized(Subsystem.ACTIVITY_LAUNCH, "ActivityStack",
                            "Prepared fallback stub intent for " + info.packageName);
                    resultBundle.putParcelable("stubIntent", fallbackStub);
                    resultBundle.putInt("result", 0);
                    return resultBundle;
                }
                int startRes = startStubIntentFromServer(fallbackStub, options);
                if (startRes < 0) {
                    Diagnostics.DiagnosticRecord rec = Diagnostics.getLastErrorForPackage(info.packageName);
                    String msg = rec != null ? rec.toString() : "Fallback stub launch failed.";
                    SubsystemState.markFailed(Subsystem.ACTIVITY_LAUNCH, "ActivityStack", msg);
                    Diagnostics.writeErrorToBundle(resultBundle, Diagnostics.STUB_ACTIVITY_FAILED, msg);
                    mService.reportLaunchDiagnostic(info.packageName, userId, Diagnostics.STUB_ACTIVITY_FAILED, msg);
                    resultBundle.putParcelable("stubIntent", fallbackStub);
                } else {
                    SubsystemState.markInitialized(Subsystem.ACTIVITY_LAUNCH, "ActivityStack",
                            "Started fallback stub intent for " + info.packageName);
                }
                resultBundle.putInt("result", startRes);
                return resultBundle;
            }
            SubsystemState.markInitialized(Subsystem.ACTIVITY_LAUNCH, "ActivityStack",
                    "Started activity inside task for " + info.packageName);
            resultBundle.putInt("result", 0);
            return resultBundle;
        }
    }

    private Intent prepareNewTaskStubIntentLocked(int userId, Intent intent, ActivityInfo info) {
        Intent destIntent = startActivityProcess(userId, null, intent, info);
        if (destIntent != null) {
            destIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            destIntent.addFlags(Intent.FLAG_ACTIVITY_MULTIPLE_TASK);
            destIntent.addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);

            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) {
                // noinspection deprecation
                destIntent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_WHEN_TASK_RESET);
            } else {
                destIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT);
            }
        }
        return destIntent;
    }

    private int startStubIntentFromServer(Intent destIntent, Bundle options) {
        try {
            Bundle finalOptions = withBackgroundLaunchAllowedOptions(options);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN) {
                VirtualCore.get().getContext().startActivity(destIntent, finalOptions);
            } else {
                VirtualCore.get().getContext().startActivity(destIntent);
            }
            return 0;
        } catch (Throwable e) {
            Diagnostics.record(Diagnostics.STUB_ACTIVITY_FAILED, "ActivityStack",
                    "Server-side stub activity launch threw " + e.getClass().getSimpleName(), e);
            return ActivityManagerCompat.START_ABORTED;
        }
    }

    private Bundle withBackgroundLaunchAllowedOptions(Bundle options) {
        if (Build.VERSION.SDK_INT < 34) {
            return options;
        }
        try {
            ActivityOptions ao = ActivityOptions.makeBasic();
            try {
                Reflect.on(ao).call("setPendingIntentBackgroundActivityStartMode", 1);
            } catch (Throwable ignored) {
            }
            try {
                Reflect.on(ao).call("setPendingIntentCreatorBackgroundActivityStartMode", 1);
            } catch (Throwable ignored) {
            }
            Bundle balBundle = ao.toBundle();
            if (options != null && balBundle != null) {
                balBundle.putAll(options);
            }
            return balBundle != null ? balBundle : options;
        } catch (Throwable ignored) {
            return options;
        }
    }

    private void scheduleFinishMarkedActivityLocked() {
        List<ActivityRecord> markedRecords = new ArrayList<>();
        synchronized (mHistory) {
            int N = mHistory.size();
            while (N-- > 0) {
                final TaskRecord task = mHistory.valueAt(N);
                synchronized (task.activities) {
                    for (final ActivityRecord r : task.activities) {
                        if (r.marked) {
                            markedRecords.add(r);
                        }
                    }
                }
            }
        }
        for (final ActivityRecord r : markedRecords) {
            VirtualRuntime.getUIHandler().post(new Runnable() {
                @Override
                public void run() {
                    if (r.process == null || r.process.client == null) {
                        mService.handleClientDead(r.process, null);
                        return;
                    }
                    try {
                        r.process.client.finishActivity(r.token);
                    } catch (RemoteException e) {
                        mService.handleClientDead(r.process, e);
                    }
                }
            });
        }
    }

    private boolean startActivityFromSourceTask(TaskRecord task, Intent destIntent, ActivityInfo info, String resultWho,
                                                int requestCode, Bundle options) {
        ActivityRecord top = topActivityInTask(task);
        if (top != null && top.process != null && top.process.client != null && top.process.client.asBinder().isBinderAlive()) {
            try {
                int res = realStartActivityLocked(top.token, destIntent, resultWho, requestCode, withBackgroundLaunchAllowedOptions(options));
                return res >= 0;
            } catch (Throwable e) {
                Diagnostics.record(Diagnostics.STUB_ACTIVITY_FAILED, "ActivityStack",
                        "realStartActivityLocked threw exception", e);
            }
        }
        return false;
    }

    private static void populateCallingPackageArgs(Class<?>[] types, Object[] args, int boundaryIndex) {
        String hostPkg = VirtualCore.get().getHostPkg();
        boolean setCallingPkg = false;
        for (int i = 0; i < boundaryIndex && i < types.length; i++) {
            if (types[i] == String.class) {
                if (!setCallingPkg) {
                    args[i] = hostPkg;
                    setCallingPkg = true;
                } else {
                    // callingFeatureId slot (API 30+): keep null unless explicit attribution exists
                    args[i] = null;
                }
            }
        }
    }

    private static Object resolveStartTarget(boolean useAtm) {
        if (useAtm && ActivityTaskManager.getService != null) {
            Object atm = ActivityTaskManager.getService.call();
            if (atm != null) {
                return atm;
            }
        }
        return ActivityManagerNative.getDefault != null ? ActivityManagerNative.getDefault.call() : null;
    }

    private int realStartActivitiesLocked(IBinder resultTo, Intent[] intents, String[] resolvedTypes, Bundle options) {
        boolean useAtm = Build.VERSION.SDK_INT >= 29
                && IActivityTaskManager.startActivities != null
                && ActivityTaskManager.getService != null;
        RefMethod<Integer> method = useAtm ? IActivityTaskManager.startActivities : IActivityManager.startActivities;
        Object service = resolveStartTarget(useAtm);
        if (method == null || service == null) {
            Diagnostics.record(Diagnostics.FRAMEWORK_HOOK_FAILED, "ActivityStack",
                    "Unavailable startActivities framework target (useAtm=" + useAtm + ")", (String) null);
            return ActivityManagerCompat.START_ABORTED;
        }
        Class<?>[] types = method.paramList();
        Object[] args = new Object[types.length];
        if (types.length > 0 && types[0] == IApplicationThread.TYPE && ActivityThread.getApplicationThread != null) {
            Object mainThread = VirtualCore.mainThread();
            if (mainThread != null) {
                args[0] = ActivityThread.getApplicationThread.call(mainThread);
            }
        }
        int intentsIndex = ArrayUtils.protoIndexOf(types, Intent[].class);
        if (intentsIndex == -1) {
            Diagnostics.record(Diagnostics.FRAMEWORK_HOOK_FAILED, "ActivityStack",
                    "Intent[] parameter missing in startActivities signature", (String) null);
            return ActivityManagerCompat.START_ABORTED;
        }
        populateCallingPackageArgs(types, args, intentsIndex);
        int resultToIndex = ArrayUtils.protoIndexOf(types, IBinder.class, intentsIndex + 1);
        if (resultToIndex == -1) {
            resultToIndex = ArrayUtils.protoIndexOf(types, IBinder.class, 1);
        }
        int optionsIndex = ArrayUtils.protoIndexOf(types, Bundle.class);
        int resolvedTypesIndex = intentsIndex + 1;
        args[intentsIndex] = intents;
        if (resultToIndex != -1) {
            args[resultToIndex] = resultTo;
        }
        if (resolvedTypesIndex < types.length && types[resolvedTypesIndex] == String[].class) {
            args[resolvedTypesIndex] = resolvedTypes;
        }
        if (optionsIndex != -1) {
            args[optionsIndex] = options;
        }
        ClassUtils.fixArgs(types, args);
        try {
            Integer res = method.callWithException(service, (Object[]) args);
            return res != null ? res : 0;
        } catch (Throwable e) {
            Diagnostics.record(Diagnostics.STUB_ACTIVITY_FAILED, "ActivityStack",
                    "realStartActivitiesLocked failed", e);
            return ActivityManagerCompat.START_ABORTED;
        }
    }

    private int realStartActivityLocked(IBinder resultTo, Intent intent, String resultWho, int requestCode,
                                        Bundle options) throws Throwable {
        boolean useAtm = Build.VERSION.SDK_INT >= 29
                && IActivityTaskManager.startActivity != null
                && ActivityTaskManager.getService != null;
        RefMethod<Integer> method = useAtm ? IActivityTaskManager.startActivity : IActivityManager.startActivity;
        Object service = resolveStartTarget(useAtm);
        if (method == null || service == null) {
            throw new IllegalStateException("Unavailable startActivity framework target (useAtm=" + useAtm + ")");
        }
        Class<?>[] types = method.paramList();
        Object[] args = new Object[types.length];
        if (types.length > 0 && types[0] == IApplicationThread.TYPE && ActivityThread.getApplicationThread != null) {
            Object mainThread = VirtualCore.mainThread();
            if (mainThread != null) {
                args[0] = ActivityThread.getApplicationThread.call(mainThread);
            }
        }
        int intentIndex = ArrayUtils.protoIndexOf(types, Intent.class);
        if (intentIndex == -1) {
            throw new IllegalStateException("Intent parameter missing in startActivity signature");
        }
        populateCallingPackageArgs(types, args, intentIndex);
        int resolvedTypeIndex = intentIndex + 1;
        int resultToIndex = ArrayUtils.protoIndexOf(types, IBinder.class, resolvedTypeIndex);
        if (resultToIndex == -1) {
            resultToIndex = ArrayUtils.protoIndexOf(types, IBinder.class, 1);
        }
        int optionsIndex = ArrayUtils.protoIndexOf(types, Bundle.class);

        args[intentIndex] = intent;
        if (resolvedTypeIndex < types.length && types[resolvedTypeIndex] == String.class) {
            args[resolvedTypeIndex] = intent.getType();
        }
        if (resultToIndex != -1) {
            args[resultToIndex] = resultTo;
            int resultWhoIndex = resultToIndex + 1;
            int requestCodeIndex = resultToIndex + 2;
            if (resultWhoIndex < types.length && types[resultWhoIndex] == String.class) {
                args[resultWhoIndex] = resultWho;
            }
            if (requestCodeIndex < types.length && (types[requestCodeIndex] == int.class || types[requestCodeIndex] == Integer.class)) {
                args[requestCodeIndex] = requestCode;
            }
        }
        if (optionsIndex != -1) {
            args[optionsIndex] = options;
        }
        ClassUtils.fixArgs(types, args);

        Integer res = method.callWithException(service, (Object[]) args);
        return res != null ? res : 0;
    }

    private String fetchStubActivity(int vpid, ActivityInfo targetInfo) {

        boolean isFloating = false;
        boolean isTranslucent = false;
        boolean showWallpaper = false;
        try {
            int[] R_Styleable_Window = R_Hide.styleable.Window.get();
            int R_Styleable_Window_windowIsTranslucent = R_Hide.styleable.Window_windowIsTranslucent.get();
            int R_Styleable_Window_windowIsFloating = R_Hide.styleable.Window_windowIsFloating.get();
            int R_Styleable_Window_windowShowWallpaper = R_Hide.styleable.Window_windowShowWallpaper.get();

            AttributeCache.Entry ent = AttributeCache.instance().get(targetInfo.packageName, targetInfo.theme,
                    R_Styleable_Window);
            if (ent != null && ent.array != null) {
                showWallpaper = ent.array.getBoolean(R_Styleable_Window_windowShowWallpaper, false);
                isTranslucent = ent.array.getBoolean(R_Styleable_Window_windowIsTranslucent, false);
                isFloating = ent.array.getBoolean(R_Styleable_Window_windowIsFloating, false);
            } else {
                Resources resources = VirtualCore.get().getResources(targetInfo.packageName);
                if (resources != null) {
                    TypedArray typedArray = null;
                    try {
                        typedArray = resources.newTheme().obtainStyledAttributes(targetInfo.theme, R_Styleable_Window);
                        if (typedArray != null) {
                            showWallpaper = typedArray.getBoolean(R_Styleable_Window_windowShowWallpaper, false);
                            isTranslucent = typedArray.getBoolean(R_Styleable_Window_windowIsTranslucent, false);
                            isFloating = typedArray.getBoolean(R_Styleable_Window_windowIsFloating, false);
                        }
                    } finally {
                        if (typedArray != null) {
                            typedArray.recycle();
                        }
                    }
                }
            }
        } catch (Throwable e) {
            VLog.w("ActivityStack", "fetchStubActivity theme lookup failed for " + targetInfo.packageName, e);
        }

        boolean isDialogStyle = isFloating || isTranslucent || showWallpaper;
        if (isDialogStyle) {
            return VASettings.getStubDialogName(vpid);
        } else {
            return VASettings.getStubActivityName(vpid);
        }
    }

    private Intent startActivityProcess(int userId, ActivityRecord sourceRecord, Intent intent, ActivityInfo info) {
        intent = new Intent(intent);
        ProcessRecord targetApp = mService.startProcessIfNeedLocked(info.processName, userId, info.packageName);
        if (targetApp == null) {
            return null;
        }
        Intent targetIntent = new Intent();
        targetIntent.setClassName(VirtualCore.get().getHostPkg(), fetchStubActivity(targetApp.vpid, info));
        ComponentName component = intent.getComponent();
        if (component == null) {
            component = ComponentUtils.toComponentName(info);
        }
        targetIntent.setType(component.flattenToString());
        StubActivityRecord saveInstance = new StubActivityRecord(intent, info,
                sourceRecord != null ? sourceRecord.component : null, userId);
        saveInstance.saveToIntent(targetIntent);
        return targetIntent;
    }

    void onActivityCreated(ProcessRecord targetApp, ComponentName component, ComponentName caller, IBinder token,
                           Intent taskRoot, String affinity, int taskId, int launchMode, int flags) {
        synchronized (mHistory) {
            optimizeTasksLocked();
            TaskRecord task = mHistory.get(taskId);
            if (task == null) {
                task = new TaskRecord(taskId, targetApp.userId, affinity, taskRoot);
                mHistory.put(taskId, task);
            }
            ActivityRecord record = new ActivityRecord(task, component, caller, token, targetApp.userId, targetApp,
                    launchMode, flags, affinity);
            synchronized (task.activities) {
                task.activities.add(record);
            }
        }
    }

    void onActivityResumed(int userId, IBinder token) {
        synchronized (mHistory) {
            optimizeTasksLocked();
            ActivityRecord r = findActivityByToken(userId, token);
            if (r != null) {
                synchronized (r.task.activities) {
                    r.task.activities.remove(r);
                    r.task.activities.add(r);
                }
            }
        }
    }

    ActivityRecord onActivityDestroyed(int userId, IBinder token) {
        synchronized (mHistory) {
            optimizeTasksLocked();
            ActivityRecord r = findActivityByToken(userId, token);
            if (r != null) {
                synchronized (r.task.activities) {
                    r.task.activities.remove(r);
                    // We shouldn't remove task at this point,
                    // it will be removed by optimizeTasksLocked().
                }
            }
            return r;
        }
    }

    void processDied(ProcessRecord record) {
        if (record == null) {
            return;
        }
        synchronized (mHistory) {
            optimizeTasksLocked();
            int N = mHistory.size();
            while (N-- > 0) {
                TaskRecord task = mHistory.valueAt(N);
                synchronized (task.activities) {
                    Iterator<ActivityRecord> iterator = task.activities.iterator();
                    while (iterator.hasNext()) {
                        ActivityRecord r = iterator.next();
                        if (r.process != null && (r.process == record || r.process.pid == record.pid)) {
                            iterator.remove();
                            if (task.activities.isEmpty()) {
                                mHistory.remove(task.taskId);
                            }
                        }
                    }
                }
            }
        }
    }

    String getPackageForToken(int userId, IBinder token) {
        synchronized (mHistory) {
            ActivityRecord r = findActivityByToken(userId, token);
            if (r != null) {
                return r.component.getPackageName();
            }
            return null;
        }
    }

    ComponentName getCallingActivity(int userId, IBinder token) {
        synchronized (mHistory) {
            ActivityRecord r = findActivityByToken(userId, token);
            if (r != null) {
                return r.caller != null ? r.caller : r.component;
            }
            return null;
        }
    }

    public String getCallingPackage(int userId, IBinder token) {
        synchronized (mHistory) {
            ActivityRecord r = findActivityByToken(userId, token);
            if (r != null) {
                return r.caller != null ? r.caller.getPackageName() : "android";
            }
            return "android";
        }
    }

    AppTaskInfo getTaskInfo(int taskId) {
        synchronized (mHistory) {
            TaskRecord task = mHistory.get(taskId);
            if (task != null) {
                return task.getAppTaskInfo();
            }
            return null;
        }
    }

    ComponentName getActivityClassForToken(int userId, IBinder token) {
        synchronized (mHistory) {
            ActivityRecord r = findActivityByToken(userId, token);
            if (r != null) {
                return r.component;
            }
            return null;
        }
    }

    private enum ClearTarget {
        NOTHING,
        SPEC_ACTIVITY,
        TASK(true),
        TOP(true);

        boolean deliverIntent;

        ClearTarget() {
            this(false);
        }

        ClearTarget(boolean deliverIntent) {
            this.deliverIntent = deliverIntent;
        }
    }

    private enum ReuseTarget {
        CURRENT, AFFINITY, DOCUMENT, MULTIPLE
    }
}