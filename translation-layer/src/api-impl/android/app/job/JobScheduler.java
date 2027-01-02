package android.app.job;

import android.atl.ATLLoadedApp;
import android.atl.ATLProcess;
import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Slog;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class JobScheduler {
	// constants of API 36 that native code and reflection look up by name
	public static final int PENDING_JOB_REASON_APP = 1;
	public static final int PENDING_JOB_REASON_APP_STANDBY = 2;
	public static final int PENDING_JOB_REASON_BACKGROUND_RESTRICTION = 3;
	public static final int PENDING_JOB_REASON_CONSTRAINT_BATTERY_NOT_LOW = 4;
	public static final int PENDING_JOB_REASON_CONSTRAINT_CHARGING = 5;
	public static final int PENDING_JOB_REASON_CONSTRAINT_CONNECTIVITY = 6;
	public static final int PENDING_JOB_REASON_CONSTRAINT_CONTENT_TRIGGER = 7;
	public static final int PENDING_JOB_REASON_CONSTRAINT_DEADLINE = 16;
	public static final int PENDING_JOB_REASON_CONSTRAINT_DEVICE_IDLE = 8;
	public static final int PENDING_JOB_REASON_CONSTRAINT_MINIMUM_LATENCY = 9;
	public static final int PENDING_JOB_REASON_CONSTRAINT_PREFETCH = 10;
	public static final int PENDING_JOB_REASON_CONSTRAINT_STORAGE_NOT_LOW = 11;
	public static final int PENDING_JOB_REASON_DEVICE_STATE = 12;
	public static final int PENDING_JOB_REASON_EXECUTING = -1;
	public static final int PENDING_JOB_REASON_INVALID_JOB_ID = -2;
	public static final int PENDING_JOB_REASON_JOB_SCHEDULER_OPTIMIZATION = 13;
	public static final int PENDING_JOB_REASON_QUOTA = 14;
	public static final int PENDING_JOB_REASON_UNDEFINED = 0;
	public static final int PENDING_JOB_REASON_USER = 15;
	public static final int RESULT_FAILURE = 0;
	public static final int RESULT_SUCCESS = 1;

	private static final String TAG = "JobScheduler";

	/* pending jobs per namespace, the default namespace is null like in AOSP; apps ask from any thread */
	private static Map<String, Map<Integer, JobInfo>> namespaces = Collections.synchronizedMap(new HashMap<>());
	private static IdentityHashMap<Class<? extends JobService>, JobService> runningServices = new IdentityHashMap<>();

	private final Context context;
	private final String namespace;
	private final Map<Integer, JobInfo> pendingJobs;

	/* AOSP: the abstract JobScheduler has a public constructor without arguments */
	public JobScheduler() {
		this(null, null);
	}

	public JobScheduler(Context context) {
		this(context, null);
	}

	private JobScheduler(Context context, String namespace) {
		this.context = context;
		this.namespace = namespace;
		this.pendingJobs = pendingJobs(namespace);
	}

	static synchronized Map<Integer, JobInfo> pendingJobs(String namespace) {
		Map<Integer, JobInfo> jobs = namespaces.get(namespace);
		if (jobs == null) {
			jobs = new ConcurrentHashMap<>();
			namespaces.put(namespace, jobs);
		}
		return jobs;
	}

	/**
	 * Get a JobScheduler instance that is dedicated to a specific namespace. Any API calls using
	 * this instance will interact with jobs in that namespace, unless the API documentation says
	 * otherwise. Attempting to update a job scheduled in another namespace will not be possible
	 * but will instead create or update the job inside the current namespace. A JobScheduler
	 * instance dedicated to a namespace must be used to schedule or update jobs in that namespace.
	 */
	public JobScheduler forNamespace(String namespace) {
		if (namespace == null) {
			throw new NullPointerException("namespace cannot be null");
		}
		if (namespace.trim().isEmpty()) {
			throw new IllegalArgumentException("namespace cannot be empty");
		}
		return new JobScheduler(context, namespace.trim().intern());
	}

	/**
	 * Get the namespace this JobScheduler instance is operating in. A {@code null} value means
	 * that the app has not specified a namespace for this instance, and it is therefore using the
	 * default namespace.
	 */
	public String getNamespace() {
		return namespace;
	}

	/**
	 * Retrieve all jobs that have been scheduled by the calling application.
	 *
	 * @return a list of all of the app's scheduled jobs.  This includes jobs that are
	 *     currently started as well as those that are still waiting to run.
	 */
	public List<JobInfo> getAllPendingJobs() {
		return new ArrayList<>(pendingJobs.values());
	};

	/* the services that run jobs through a JobServiceEngine (AOSP binds them; here they live on like a JobService) */
	private static Map<String, JobServiceEngine> engines = new ConcurrentHashMap<>();

	/* AOSP JobScheduler.enqueue(): the work goes to the job with this id that is running, else the job is started with
	 * it; the service takes it with JobParameters.dequeueWork() */
	public int enqueue(JobInfo job, JobWorkItem work) {
		if (work == null) {
			throw new NullPointerException("work is null");
		}
		JobInfo running = pendingJobs.get(job.getId());
		if (running != null && running.workParams != null && running.workParams.enqueueWork(work))
			return 1; //RESULT_SUCCESS
		JobParameters params = new JobParameters(job, namespace);
		params.enqueueWork(work);
		job.workParams = params;
		pendingJobs.put(job.getId(), job);
		new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
			@Override
			public void run() {
				try {
					start(job, params, this);
				} catch (ReflectiveOperationException e) {
					e.printStackTrace();
				}
			}
		}, job.minLatencyMillis);
		return 1; //RESULT_SUCCESS
	}

	/* starts a job in the process that the app's manifest gives its service; restart runs when it is to run again */
	private void start(JobInfo job, JobParameters params, Runnable restart) throws ReflectiveOperationException {
		String className = job.getService().getClassName();
		String process = context.get_atl_loaded_app().serviceProcessName(className);
		job.running = true;
		if (process != null && !process.equals(ATLProcess.myProcessName())
		    && context.get_atl_loaded_app() == ATLLoadedApp.getPrimaryApplication()) {
			new Elsewhere(job, restart, params).bind();
			return;
		}
		Class<?> cls = context.get_atl_loaded_app().loadClass(className);
		started(job, params);
		boolean result;
		if (JobService.class.isAssignableFrom(cls))
			result = jobService(cls.asSubclass(JobService.class)).onStartJob(params);
		else
			result = engine(cls.asSubclass(android.app.Service.class), job).onStartJob(params);
		Slog.i(TAG, "onStartJob() returned " + result);
	}

	private JobService jobService(Class<? extends JobService> cls) throws ReflectiveOperationException {
		if (!runningServices.containsKey(cls)) {
			JobService service = cls.getConstructor().newInstance();
			ATLLoadedApp atlLoadedApp = context.get_atl_loaded_app();
			service.attachBaseContext(atlLoadedApp.createContext(null, null, atlLoadedApp.pkg.applicationInfo.theme));
			service.onCreate();
			runningServices.put(cls, service);
		}
		return runningServices.get(cls);
	}

	/* the engine of a service that is no JobService: created and bound like AOSP's JobServiceContext does */
	private JobServiceEngine engine(Class<? extends android.app.Service> cls, JobInfo job) throws ReflectiveOperationException {
		JobServiceEngine engine = engines.get(cls.getName());
		if (engine == null) {
			android.app.Service service = cls.getConstructor().newInstance();
			ATLLoadedApp atlLoadedApp = context.get_atl_loaded_app();
			service.attachBaseContext(atlLoadedApp.createContext(null, null, atlLoadedApp.pkg.applicationInfo.theme));
			service.onCreate();
			android.os.IBinder binder = service.onBind(new android.content.Intent().setComponent(job.getService()));
			if (!(binder instanceof JobServiceEngine.EngineBinder))
				throw new IllegalArgumentException(cls.getName() + " is no job service");
			engine = ((JobServiceEngine.EngineBinder)binder).engine;
			engines.put(cls.getName(), engine);
		}
		return engine;
	}

	/* the parameters of the jobs that are running, which onStopJob() gets when the job is cancelled */
	private static IdentityHashMap<JobInfo, JobParameters> startedParams = new IdentityHashMap<>();

	private static void started(JobInfo job, JobParameters params) {
		startedParams.values().removeIf(p -> !p.jobInfo.running);
		startedParams.put(job, params);
	}

	/* starts a scheduled job once its delay or its trigger content change is due */
	private final class Start implements Runnable {
		private final JobInfo job;
		/* AOSP JobStatus.changedUris/changedAuthorities, handed to the service in the JobParameters */
		Uri[] changedUris;
		String[] changedAuthorities;

		Start(JobInfo job) {
			this.job = job;
		}

		@Override
		public void run() {
			if (pendingJobs.get(job.getId()) != job)
				return; // cancelled meanwhile
			try {
				JobParameters params = new JobParameters(job, namespace);
				params.triggeredContentUris = changedUris;
				params.triggeredContentAuthorities = changedAuthorities;
				start(job, params, this);
			} catch (ReflectiveOperationException e) {
				e.printStackTrace();
			}
		}
	}

	/* the jobs that run in another process of the app */
	private static final Map<JobInfo, Elsewhere> elsewhere = Collections.synchronizedMap(new IdentityHashMap<>());

	/* AOSP JobServiceContext: binds the service of a job, starts the job and waits for its end */
	private final class Elsewhere extends android.os.Binder implements android.content.ServiceConnection {
		private final JobInfo job;
		private final Runnable restart;
		private final JobParameters params;
		private android.os.IBinder service;

		Elsewhere(JobInfo job, Runnable restart, JobParameters params) {
			this.job = job;
			this.restart = restart;
			this.params = params;
		}

		void bind() {
			elsewhere.put(job, this);
			if (!context.bindService(new android.content.Intent().setComponent(job.getService()), this, Context.BIND_AUTO_CREATE))
				done(false);
		}

		@Override
		public void onServiceConnected(android.content.ComponentName name, android.os.IBinder service) {
			if (elsewhere.get(job) != this)
				return;
			this.service = service;
			android.os.Parcel data = android.os.Parcel.obtain();
			JobServiceBinder.writeStart(data, params, this);
			send(JobServiceBinder.START_JOB, data);
		}

		@Override
		public void onServiceDisconnected(android.content.ComponentName name) {
			done(false);
		}

		@Override
		public void onNullBinding(android.content.ComponentName name) {
			done(false);
		}

		@Override
		protected boolean onTransact(int code, android.os.Parcel data, android.os.Parcel reply, int flags) throws android.os.RemoteException {
			switch (code) {
				case JobServiceBinder.JOB_FINISHED: {
					boolean again = data.readInt() != 0;
					new Handler(Looper.getMainLooper()).post(() -> done(again));
					return true;
				}
				case JobServiceBinder.DEQUEUE_WORK: {
					JobWorkItem work = params.dequeueWork();
					reply.writeTypedObject(work, 0);
					if (work == null && params.isFinished())
						new Handler(Looper.getMainLooper()).post(() -> done(false));
					return true;
				}
				case JobServiceBinder.COMPLETE_WORK:
					reply.writeInt(params.completeWork(data.readInt()) ? 1 : 0);
					return true;
				default:
					return super.onTransact(code, data, reply, flags);
			}
		}

		private void send(int code, android.os.Parcel data) {
			try {
				service.transact(code, data, null, android.os.IBinder.FLAG_ONEWAY);
			} catch (android.os.RemoteException e) {
				Slog.w(TAG, job.getService() + ": " + e);
			}
		}

		void stop(int reason) {
			if (service != null) {
				android.os.Parcel data = android.os.Parcel.obtain();
				data.writeStrongBinder(this);
				data.writeInt(reason);
				send(JobServiceBinder.STOP_JOB, data);
			}
			context.unbindService(this);
		}

		private void done(boolean again) {
			if (!elsewhere.remove(job, this))
				return; // cancelled meanwhile
			job.running = false;
			context.unbindService(this);
			if (pendingJobs.get(job.getId()) != job)
				return;
			if (again)
				params.stopWork();
			if (again || job.periodicMillis != 0)
				new Handler(Looper.getMainLooper()).postDelayed(restart, again ? job.initialBackoffMillis : job.periodicMillis);
			else
				params.finish();
		}
	}

	public int schedule(JobInfo job) {
		Slog.i(TAG, "JobScheduler.schedule() called with job: " + job);
		if (pendingJobs.containsKey(job.getId()))
			return 1; //RESULT_SUCCESS
		pendingJobs.put(job.getId(), job);
		Start start = new Start(job);
		if (job.getTriggerContentUris() != null)
			contentTriggers.put(job, new ContentTrigger(job, start));
		else
			new Handler(Looper.getMainLooper()).postDelayed(start, job.minLatencyMillis);
		return 1; //RESULT_SUCCESS
	}

	/* the jobs that wait for a change of their trigger content URIs */
	private static IdentityHashMap<JobInfo, ContentTrigger> contentTriggers = new IdentityHashMap<>();

	/* AOSP ContentObserverController: a job with trigger content URIs runs only after a change of one of them was
	 * reported, getTriggerContentUpdateDelay() after the last change and at most getTriggerContentMaxDelay() after
	 * the first one (JobStatus: default 10 s / 2 min, at least 500 ms / 1 s); then the observers go */
	private final class ContentTrigger extends android.database.ContentObserver {
		private final JobInfo job;
		private final Start start;
		private final Handler handler = new Handler(Looper.getMainLooper());
		private final Runnable trigger = new Runnable() {
			@Override
			public void run() {
				detach();
				start.changedUris = changedUris.toArray(new Uri[0]);
				start.changedAuthorities = changedAuthorities.toArray(new String[0]);
				handler.postDelayed(start, Math.max(0, scheduled + job.minLatencyMillis - android.os.SystemClock.elapsedRealtime()));
			}
		};
		private final long scheduled = android.os.SystemClock.elapsedRealtime();
		private boolean pending;
		/* AOSP ContentObserverController.ObserverInstance: the changed URIs (at most 50) and authorities */
		private final LinkedHashSet<Uri> changedUris = new LinkedHashSet<>();
		private final LinkedHashSet<String> changedAuthorities = new LinkedHashSet<>();

		ContentTrigger(JobInfo job, Start start) {
			super(new Handler(Looper.getMainLooper()));
			this.job = job;
			this.start = start;
			for (JobInfo.TriggerContentUri uri : job.getTriggerContentUris())
				context.getContentResolver().registerContentObserver(uri.getUri(),
				    (uri.getFlags() & JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS) != 0, this);
		}

		@Override
		public void onChange(boolean selfChange, Uri uri) {
			if (uri != null) {
				if (changedUris.size() < 50)
					changedUris.add(uri);
				changedAuthorities.add(uri.getAuthority());
			}
			if (!pending) {
				pending = true;
				long max = job.getTriggerContentMaxDelay();
				handler.postDelayed(trigger, max < 0 ? 2 * 60 * 1000 : Math.max(max, 1000));
			}
			handler.removeCallbacks(trigger, this);
			long update = job.getTriggerContentUpdateDelay();
			handler.postAtTime(trigger, this, android.os.SystemClock.uptimeMillis() + (update < 0 ? 10 * 1000 : Math.max(update, 500)));
		}

		void detach() {
			handler.removeCallbacksAndMessages(null);
			context.getContentResolver().unregisterContentObserver(this);
			contentTriggers.remove(job);
		}
	}

	public JobInfo getPendingJob(int jobId) {
		return pendingJobs.get(jobId);
	}

	/**
	 * Cancel all jobs that have been scheduled in the current namespace by the calling
	 * application.
	 */
	public void cancelAll() {
		for (Integer id : new ArrayList<>(pendingJobs.keySet()))
			cancel(id);
	}

	/**
	 * Cancel all jobs that have been scheduled by the calling application, regardless of
	 * namespace.
	 */
	public void cancelInAllNamespaces() {
		for (String ns : new ArrayList<>(namespaces.keySet()))
			new JobScheduler(context, ns).cancelAll();
	}

	/**
	 * Retrieve all jobs that have been scheduled by the calling application, keyed by namespace.
	 */
	public Map<String, List<JobInfo>> getPendingJobsInAllNamespaces() {
		Map<String, List<JobInfo>> result = new HashMap<>();
		for (Map.Entry<String, Map<Integer, JobInfo>> e : namespaces.entrySet())
			if (!e.getValue().isEmpty())
				result.put(e.getKey(), new ArrayList<>(e.getValue().values()));
		return result;
	}

	public void cancel(int id) {
		JobInfo job = pendingJobs.remove(id);
		ContentTrigger trigger = job != null ? contentTriggers.get(job) : null;
		if (trigger != null)
			trigger.detach();
		Elsewhere other = job != null ? elsewhere.remove(job) : null;
		if (other != null) {
			job.running = false;
			other.stop(JobParameters.STOP_REASON_CANCELLED_BY_APP);
			return;
		}
		JobParameters params = job != null && job.running ? startedParams.remove(job) : null;
		if (params != null) {
			/* AOSP JobServiceContext.cancelExecutingJobLocked(): the service is told with onStopJob() */
			params.stopReason = JobParameters.STOP_REASON_CANCELLED_BY_APP;
			new Handler(Looper.getMainLooper()).post(new Runnable() {
				@Override
				public void run() {
					Object service = runningServices.get(loadClass(job));
					if (service == null) {
						service = engines.get(job.getService().getClassName());
					}
					if (service instanceof JobService)
						((JobService)service).onStopJob(params);
					else if (service instanceof JobServiceEngine)
						((JobServiceEngine)service).onStopJob(params);
					job.running = false;
				}
			});
		}
	}

	private Class<?> loadClass(JobInfo job) {
		try {
			return context.get_atl_loaded_app().loadClass(job.getService().getClassName());
		} catch (ClassNotFoundException e) {
			return null;
		}
	}

	/** AOSP: why a job does not run yet: PENDING_JOB_REASON_UNDEFINED (0), or _INVALID_JOB_ID (-2) for an unknown one */
	public int getPendingJobReason(int jobId) {
		return getPendingJob(jobId) != null ? 0 : -2;
	}
}
