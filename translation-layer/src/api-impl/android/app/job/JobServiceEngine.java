package android.app.job;

import android.app.Service;
import android.os.IBinder;

/* AOSP android.app.job.JobServiceEngine: the job side of a service that runs jobs without being a JobService
 * (androidx JobIntentService). AOSP's JobScheduler binds the service and calls the IJobService binder from
 * getBinder(); ATL's JobScheduler does so for a service in another process (android:process) and calls the engine
 * behind that binder directly for one in its own. */
public abstract class JobServiceEngine {

	/* the binder that onBind() of the service returns */
	static final class EngineBinder extends JobServiceBinder {
		final JobServiceEngine engine;

		EngineBinder(JobServiceEngine engine) {
			this.engine = engine;
		}

		@Override
		boolean startJob(JobParameters params) {
			return engine.onStartJob(params);
		}

		@Override
		boolean stopJob(JobParameters params) {
			return engine.onStopJob(params);
		}
	}

	private final EngineBinder mBinder;

	public JobServiceEngine(Service service) {
		mBinder = new EngineBinder(this);
	}

	public final IBinder getBinder() {
		return mBinder;
	}

	public abstract boolean onStartJob(JobParameters params);

	public abstract boolean onStopJob(JobParameters params);

	/* AOSP JobServiceEngine.jobFinished() */
	public void jobFinished(JobParameters params, boolean wantsReschedule) {
		if (params == null) {
			throw new NullPointerException("params");
		}
		if (params.remote)
			mBinder.finished(params, wantsReschedule);
		else
			params.finish();
	}
}
