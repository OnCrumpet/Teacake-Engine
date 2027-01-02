package android.app.job;

import android.net.Uri;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Slog;
import java.util.HashMap;

/**
 * AOSP's IJobService: what a JobService or JobServiceEngine in another process of the app (android:process) gives the
 * JobScheduler, which starts and stops its jobs through it, hands out the work of enqueue() at a callback binder and
 * hears there when a job is done.
 */
abstract class JobServiceBinder extends Binder {
	private static final String TAG = "JobService";

	static final int START_JOB = IBinder.FIRST_CALL_TRANSACTION;
	static final int STOP_JOB = IBinder.FIRST_CALL_TRANSACTION + 1;
	/* to the callback binder */
	static final int JOB_FINISHED = IBinder.FIRST_CALL_TRANSACTION;
	static final int DEQUEUE_WORK = IBinder.FIRST_CALL_TRANSACTION + 1;
	static final int COMPLETE_WORK = IBinder.FIRST_CALL_TRANSACTION + 2;

	private final Handler handler = new Handler(Looper.getMainLooper());
	private final HashMap<IBinder, JobParameters> jobs = new HashMap<>();

	abstract boolean startJob(JobParameters params);

	abstract boolean stopJob(JobParameters params);

	static void writeStart(Parcel data, JobParameters params, IBinder callback) {
		params.jobInfo.writeToParcel(data, 0);
		data.writeString(params.namespace);
		data.writeTypedArray(params.triggeredContentUris, 0);
		data.writeStringArray(params.triggeredContentAuthorities);
		data.writeStrongBinder(callback);
	}

	@Override
	protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) throws RemoteException {
		switch (code) {
			case START_JOB: {
				JobParameters params = new JobParameters(JobInfo.CREATOR.createFromParcel(data), data.readString());
				params.triggeredContentUris = data.createTypedArray(Uri.CREATOR);
				params.triggeredContentAuthorities = data.createStringArray();
				IBinder callback = data.readStrongBinder();
				params.callback = callback;
				params.remote = true;
				handler.post(() -> {
					jobs.put(callback, params);
					params.jobInfo.running = true;
					/* AOSP JobServiceContext: a job whose onStartJob() returns false is done */
					if (!startJob(params))
						finished(params, false);
				});
				return true;
			}
			case STOP_JOB: {
				IBinder callback = data.readStrongBinder();
				int reason = data.readInt();
				handler.post(() -> {
					JobParameters params = jobs.remove(callback);
					if (params == null)
						return; // done meanwhile
					params.stopReason = reason;
					params.callback = null;
					stopJob(params);
				});
				return true;
			}
			default:
				return super.onTransact(code, data, reply, flags);
		}
	}

	/* JobService.jobFinished(), which a job may call from any thread */
	void finished(JobParameters params, boolean needsReschedule) {
		IBinder callback = params.callback;
		if (callback == null)
			return;
		params.callback = null;
		handler.post(() -> jobs.remove(callback));
		Parcel data = Parcel.obtain();
		data.writeInt(needsReschedule ? 1 : 0);
		try {
			callback.transact(JOB_FINISHED, data, null, IBinder.FLAG_ONEWAY);
		} catch (RemoteException e) {
			Slog.w(TAG, "jobFinished: " + e);
		}
	}
}
