/*
 * Copyright (C) 2010 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package android.app;

import android.content.SharedPreferences;
import android.os.Build;
import android.os.FileUtils;
import android.os.Handler;
import android.os.Looper;
import android.system.ErrnoException;
import android.system.Os;
import android.system.StructStat;
import android.system.StructTimespec;
import android.util.Log;
import com.android.internal.util.XmlUtils;
import dalvik.system.BlockGuard;
import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import libcore.io.IoUtils;
import org.xmlpull.v1.XmlPullParserException;

public final class SharedPreferencesImpl implements SharedPreferences {
	private static final String TAG = "SharedPreferencesImpl";
	private static final Object CONTENT = new Object();

	// Lock ordering rules:
	//  - acquire SharedPreferencesImpl.mLock before EditorImpl.mLock
	//  - acquire mWritingToDiskLock before EditorImpl.mLock

	private final File mFile;
	private final File mBackupFile;
	private final int mMode;
	private final Object mLock = new Object();
	private final Object mWritingToDiskLock = new Object();

	private Map<String, Object> mMap;
	private Throwable mThrowable;

	private int mDiskWritesInFlight = 0;

	private boolean mLoaded = false;

	private StructTimespec mStatTimestamp;

	private long mStatSize;

	private final WeakHashMap<OnSharedPreferenceChangeListener, Object> mListeners =
			new WeakHashMap<OnSharedPreferenceChangeListener, Object>();

	/** Current memory state (always increasing) */
	private long mCurrentMemoryStateGeneration;

	/** Latest memory state that was committed to disk */
	private long mDiskStateGeneration;

	private static final ThreadPoolExecutor sLoadExecutor = new ThreadPoolExecutor(0, 1, 10L,
			TimeUnit.SECONDS, new LinkedBlockingQueue<Runnable>(),
			new SharedPreferencesThreadFactory());

	public SharedPreferencesImpl(File file, int mode) {
		mFile = file;
		mBackupFile = makeBackupFile(file);
		mMode = mode;
		mLoaded = false;
		mMap = null;
		mThrowable = null;
		startLoadFromDisk();
	}

	private void startLoadFromDisk() {
		synchronized (mLock) {
			mLoaded = false;
		}

		sLoadExecutor.execute(() -> {
			loadFromDisk();
		});
	}

	private void loadFromDisk() {
		synchronized (mLock) {
			if (mLoaded) {
				return;
			}
			if (mBackupFile.exists()) {
				mFile.delete();
				mBackupFile.renameTo(mFile);
			}
		}

		// Debugging
		if (mFile.exists() && !mFile.canRead()) {
			Log.w(TAG, "Attempt to read preferences file " + mFile + " without permission");
		}

		Map<String, Object> map = null;
		StructStat stat = null;
		Throwable thrown = null;
		try {
			stat = Os.stat(mFile.getPath());
			if (mFile.canRead()) {
				BufferedInputStream str = null;
				try {
					str = new BufferedInputStream(
							new FileInputStream(mFile), 16 * 1024);
					map = (Map<String, Object>) XmlUtils.readMapXml(str);
				} catch (Exception e) {
					Log.w(TAG, "Cannot read " + mFile.getAbsolutePath(), e);
				} finally {
					IoUtils.closeQuietly(str);
				}
			}
		} catch (ErrnoException e) {
			// An errno exception means the stat failed. Treat as empty/non-existing by
			// ignoring.
		} catch (Throwable t) {
			thrown = t;
		}

		synchronized (mLock) {
			mLoaded = true;
			mThrowable = thrown;

			// It's important that we always signal waiters, even if we'll make
			// them fail with an exception. The try-finally is pretty wide, but
			// better safe than sorry.
			try {
				if (thrown == null) {
					if (map != null) {
						mMap = map;
						mStatTimestamp = stat.st_mtim;
						mStatSize = stat.st_size;
					} else {
						mMap = new HashMap<>();
					}
				}
				// In case of a thrown exception, we retain the old map. That allows
				// any open editors to commit and store updates.
			} catch (Throwable t) {
				mThrowable = t;
			} finally {
				mLock.notifyAll();
			}
		}
	}

	static File makeBackupFile(File prefsFile) {
		return new File(prefsFile.getPath() + ".bak");
	}

	void startReloadIfChangedUnexpectedly() {
		synchronized (mLock) {
			// TODO: wait for any pending writes to disk?
			if (!hasFileChangedUnexpectedly()) {
				return;
			}
			startLoadFromDisk();
		}
	}

	// Has the file changed out from under us?  i.e. writes that
	// we didn't instigate.
	private boolean hasFileChangedUnexpectedly() {
		synchronized (mLock) {
			if (mDiskWritesInFlight > 0) {
				// If we know we caused it, it's not unexpected.
				return false;
			}
		}

		final StructStat stat;
		try {
			/*
			 * Metadata operations don't usually count as a block guard
			 * violation, but we explicitly want this one.
			 */
			BlockGuard.getThreadPolicy().onReadFromDisk();
			stat = Os.stat(mFile.getPath());
		} catch (ErrnoException e) {
			return true;
		}

		synchronized (mLock) {
			return !stat.st_mtim.equals(mStatTimestamp) || mStatSize != stat.st_size;
		}
	}

	@Override
	public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {
		synchronized(mLock) {
			mListeners.put(listener, CONTENT);
		}
	}

	@Override
	public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {
		synchronized(mLock) {
			mListeners.remove(listener);
		}
	}

	private void awaitLoadedLocked() {
		if (!mLoaded) {
			// Raise an explicit StrictMode onReadFromDisk for this
			// thread, since the real read will be in a different
			// thread and otherwise ignored by StrictMode.
			BlockGuard.getThreadPolicy().onReadFromDisk();
		}
		while (!mLoaded) {
			try {
				mLock.wait();
			} catch (InterruptedException unused) {
			}
		}
		if (mThrowable != null) {
			throw new IllegalStateException(mThrowable);
		}
	}

	@Override
	public Map<String, ?> getAll() {
		synchronized (mLock) {
			awaitLoadedLocked();
			//noinspection unchecked
			return new HashMap<String, Object>(mMap);
		}
	}

	@Override
	public String getString(String key, String defValue) {
		synchronized (mLock) {
			awaitLoadedLocked();
			String v = (String)mMap.get(key);
			return v != null ? v : defValue;
		}
	}

	@Override
	public Set<String> getStringSet(String key, Set<String> defValues) {
		synchronized (mLock) {
			awaitLoadedLocked();
			Set<String> v = (Set<String>) mMap.get(key);
			return v != null ? v : defValues;
		}
	}

	@Override
	public int getInt(String key, int defValue) {
		synchronized (mLock) {
			awaitLoadedLocked();
			Integer v = (Integer)mMap.get(key);
			return v != null ? v : defValue;
		}
	}
	@Override
	public long getLong(String key, long defValue) {
		synchronized (mLock) {
			awaitLoadedLocked();
			Long v = (Long)mMap.get(key);
			return v != null ? v : defValue;
		}
	}
	@Override
	public float getFloat(String key, float defValue) {
		synchronized (mLock) {
			awaitLoadedLocked();
			Float v = (Float)mMap.get(key);
			return v != null ? v : defValue;
		}
	}
	@Override
	public boolean getBoolean(String key, boolean defValue) {
		synchronized (mLock) {
			awaitLoadedLocked();
			Boolean v = (Boolean)mMap.get(key);
			return v != null ? v : defValue;
		}
	}

	@Override
	public boolean contains(String key) {
		synchronized (mLock) {
			awaitLoadedLocked();
			return mMap.containsKey(key);
		}
	}

	@Override
	public Editor edit() {
		// TODO: remove the need to call awaitLoadedLocked() when
		// requesting an editor.  will require some work on the
		// Editor, but then we should be able to do:
		//
		//      context.getSharedPreferences(..).edit().putString(..).apply()
		//
		// ... all without blocking.
		synchronized (mLock) {
			awaitLoadedLocked();
		}

		return new EditorImpl();
	}

	// Return value from EditorImpl#commitToMemory()
	private static class MemoryCommitResult {
		final long memoryStateGeneration;
		final boolean keysCleared;
		final List<String> keysModified;
		final Set<OnSharedPreferenceChangeListener> listeners;
		final Map<String, Object> mapToWriteToDisk;
		final CountDownLatch writtenToDiskLatch = new CountDownLatch(1);

		volatile boolean writeToDiskResult = false;
		boolean wasWritten = false;

		private MemoryCommitResult(long memoryStateGeneration, boolean keysCleared,
				List<String> keysModified,
				Set<OnSharedPreferenceChangeListener> listeners,
				Map<String, Object> mapToWriteToDisk) {
			this.memoryStateGeneration = memoryStateGeneration;
			this.keysCleared = keysCleared;
			this.keysModified = keysModified;
			this.listeners = listeners;
			this.mapToWriteToDisk = mapToWriteToDisk;
		}

		void setDiskWriteResult(boolean wasWritten, boolean result) {
			this.wasWritten = wasWritten;
			writeToDiskResult = result;
			writtenToDiskLatch.countDown();
		}
	}

	public final class EditorImpl implements Editor {
		private final Object mEditorLock = new Object();

		private final Map<String, Object> mModified = new HashMap<>();

		private boolean mClear = false;

		@Override
		public Editor putString(String key, String value) {
			synchronized (mEditorLock) {
				mModified.put(key, value);
				return this;
			}
		}
		@Override
		public Editor putStringSet(String key, Set<String> values) {
			synchronized (mEditorLock) {
				mModified.put(key,
						(values == null) ? null : new HashSet<String>(values));
				return this;
			}
		}
		@Override
		public Editor putInt(String key, int value) {
			synchronized (mEditorLock) {
				mModified.put(key, value);
				return this;
			}
		}
		@Override
		public Editor putLong(String key, long value) {
			synchronized (mEditorLock) {
				mModified.put(key, value);
				return this;
			}
		}
		@Override
		public Editor putFloat(String key, float value) {
			synchronized (mEditorLock) {
				mModified.put(key, value);
				return this;
			}
		}
		@Override
		public Editor putBoolean(String key, boolean value) {
			synchronized (mEditorLock) {
				mModified.put(key, value);
				return this;
			}
		}

		@Override
		public Editor remove(String key) {
			synchronized (mEditorLock) {
				mModified.put(key, this);
				return this;
			}
		}

		@Override
		public Editor clear() {
			synchronized (mEditorLock) {
				mClear = true;
				return this;
			}
		}

		@Override
		public void apply() {
			final MemoryCommitResult mcr = commitToMemory();
			final Runnable awaitCommit = new Runnable() {
					@Override
					public void run() {
						try {
							mcr.writtenToDiskLatch.await();
						} catch (InterruptedException ignored) {
						}
					}
				};

			QueuedWork.addFinisher(awaitCommit);

			Runnable postWriteRunnable = new Runnable() {
					@Override
					public void run() {
						awaitCommit.run();
						QueuedWork.removeFinisher(awaitCommit);
					}
				};

			SharedPreferencesImpl.this.enqueueDiskWrite(mcr, postWriteRunnable);

			// Okay to notify the listeners before it's hit disk
			// because the listeners should always get the same
			// SharedPreferences instance back, which has the
			// changes reflected in memory.
			notifyListeners(mcr);
		}

		// Returns true if any changes were made
		private MemoryCommitResult commitToMemory() {
			long memoryStateGeneration;
			boolean keysCleared = false;
			List<String> keysModified = null;
			Set<OnSharedPreferenceChangeListener> listeners = null;
			Map<String, Object> mapToWriteToDisk;

			synchronized (SharedPreferencesImpl.this.mLock) {
				// We optimistically don't make a deep copy until
				// a memory commit comes in when we're already
				// writing to disk.
				if (mDiskWritesInFlight > 0) {
					// We can't modify our mMap as a currently
					// in-flight write owns it.  Clone it before
					// modifying it.
					// noinspection unchecked
					mMap = new HashMap<String, Object>(mMap);
				}
				mapToWriteToDisk = mMap;
				mDiskWritesInFlight++;

				boolean hasListeners = mListeners.size() > 0;
				if (hasListeners) {
					keysModified = new ArrayList<String>();
					listeners = new HashSet<OnSharedPreferenceChangeListener>(mListeners.keySet());
				}

				synchronized (mEditorLock) {
					boolean changesMade = false;

					if (mClear) {
						if (!mapToWriteToDisk.isEmpty()) {
							changesMade = true;
							mapToWriteToDisk.clear();
						}
						keysCleared = true;
						mClear = false;
					}

					for (Map.Entry<String, Object> e : mModified.entrySet()) {
						String k = e.getKey();
						Object v = e.getValue();
						// "this" is the magic value for a removal mutation. In addition,
						// setting a value to "null" for a given key is specified to be
						// equivalent to calling remove on that key.
						if (v == this || v == null) {
							if (!mapToWriteToDisk.containsKey(k)) {
								continue;
							}
							mapToWriteToDisk.remove(k);
						} else {
							if (mapToWriteToDisk.containsKey(k)) {
								Object existingValue = mapToWriteToDisk.get(k);
								if (existingValue != null && existingValue.equals(v)) {
									continue;
								}
							}
							mapToWriteToDisk.put(k, v);
						}

						changesMade = true;
						if (hasListeners) {
							keysModified.add(k);
						}
					}

					mModified.clear();

					if (changesMade) {
						mCurrentMemoryStateGeneration++;
					}

					memoryStateGeneration = mCurrentMemoryStateGeneration;
				}
			}
			return new MemoryCommitResult(memoryStateGeneration, keysCleared, keysModified,
					listeners, mapToWriteToDisk);
		}

		@Override
		public boolean commit() {
			MemoryCommitResult mcr = commitToMemory();

			SharedPreferencesImpl.this.enqueueDiskWrite(
				mcr, null /* sync write on this thread okay */);
			try {
				mcr.writtenToDiskLatch.await();
			} catch (InterruptedException e) {
				return false;
			}
			notifyListeners(mcr);
			return mcr.writeToDiskResult;
		}

		private void notifyListeners(final MemoryCommitResult mcr) {
			if (mcr.listeners == null || (mcr.keysModified == null && !mcr.keysCleared)) {
				return;
			}
			if (Looper.myLooper() == Looper.getMainLooper()) {
				/* CALLBACK_ON_CLEAR_CHANGE */
				Application app = ActivityThread.currentApplication();
				if (mcr.keysCleared && app != null && app.getApplicationInfo().targetSdkVersion >= Build.VERSION_CODES.R) {
					for (OnSharedPreferenceChangeListener listener : mcr.listeners) {
						if (listener != null) {
							listener.onSharedPreferenceChanged(SharedPreferencesImpl.this, null);
						}
					}
				}
				for (int i = mcr.keysModified.size() - 1; i >= 0; i--) {
					final String key = mcr.keysModified.get(i);
					for (OnSharedPreferenceChangeListener listener : mcr.listeners) {
						if (listener != null) {
							listener.onSharedPreferenceChanged(SharedPreferencesImpl.this, key);
						}
					}
				}
			} else {
				// Run this function on the main thread.
				new Handler(Looper.getMainLooper()).post(() -> notifyListeners(mcr));
			}
		}
	}

	/**
	 * Enqueue an already-committed-to-memory result to be written
	 * to disk.
	 *
	 * They will be written to disk one-at-a-time in the order
	 * that they're enqueued.
	 *
	 * @param postWriteRunnable if non-null, we're being called
	 *   from apply() and this is the runnable to run after
	 *   the write proceeds.  if null (from a regular commit()),
	 *   then we're allowed to do this disk write on the main
	 *   thread (which in addition to reducing allocations and
	 *   creating a background thread, this has the advantage that
	 *   we catch them in userdebug StrictMode reports to convert
	 *   them where possible to apply() ...)
	 */
	private void enqueueDiskWrite(final MemoryCommitResult mcr,
								  final Runnable postWriteRunnable) {
		final boolean isFromSyncCommit = (postWriteRunnable == null);

		final Runnable writeToDiskRunnable = new Runnable() {
				@Override
				public void run() {
					synchronized (mWritingToDiskLock) {
						writeToFile(mcr, isFromSyncCommit);
					}
					synchronized (mLock) {
						mDiskWritesInFlight--;
					}
					if (postWriteRunnable != null) {
						postWriteRunnable.run();
					}
				}
			};

		// Typical #commit() path with fewer allocations, doing a write on
		// the current thread.
		if (isFromSyncCommit) {
			boolean wasEmpty = false;
			synchronized (mLock) {
				wasEmpty = mDiskWritesInFlight == 1;
			}
			if (wasEmpty) {
				writeToDiskRunnable.run();
				return;
			}
		}

		QueuedWork.queue(writeToDiskRunnable, !isFromSyncCommit);
	}

	private static FileOutputStream createFileOutputStream(File file) {
		FileOutputStream str = null;
		try {
			str = new FileOutputStream(file);
		} catch (FileNotFoundException e) {
			File parent = file.getParentFile();
			if (!parent.mkdir()) {
				Log.e(TAG, "Couldn't create directory for SharedPreferences file " + file);
				return null;
			}
			try {
				str = new FileOutputStream(file);
			} catch (FileNotFoundException e2) {
				Log.e(TAG, "Couldn't create SharedPreferences file " + file, e2);
			}
		}
		return str;
	}

	/* AOSP renames the file to the backup, writes a new one, syncs it and removes the backup. ATL writes the new one
	 * beside the old one and puts it in its place: a crash leaves one of the two whole, also without the fsync() that
	 * commit() would have the main thread wait for on a slow disk. Only the writes of apply() are synced, on
	 * QueuedWork's thread. */
	private void writeToFile(MemoryCommitResult mcr, boolean isFromSyncCommit) {
		if (mFile.exists()) {
			boolean needsWrite = false;

			// Only need to write if the disk state is older than this commit
			if (mDiskStateGeneration < mcr.memoryStateGeneration) {
				if (isFromSyncCommit) {
					needsWrite = true;
				} else {
					synchronized (mLock) {
						// No need to persist intermediate states. Just wait for the latest state to
						// be persisted.
						if (mCurrentMemoryStateGeneration == mcr.memoryStateGeneration) {
							needsWrite = true;
						}
					}
				}
			}

			if (!needsWrite) {
				mcr.setDiskWriteResult(false, true);
				return;
			}
		}

		File newFile = new File(mFile.getPath() + ".new");
		try (FileOutputStream str = createFileOutputStream(newFile)) {
			if (str == null) {
				mcr.setDiskWriteResult(false, false);
				return;
			}
			XmlUtils.writeMapXml(mcr.mapToWriteToDisk, str);
			if (!isFromSyncCommit)
				FileUtils.sync(str);
			Os.rename(newFile.getPath(), mFile.getPath());

			final StructStat stat = Os.fstat(str.getFD());
			synchronized (mLock) {
				mStatTimestamp = stat.st_mtim;
				mStatSize = stat.st_size;
			}

			mDiskStateGeneration = mcr.memoryStateGeneration;

			mcr.setDiskWriteResult(true, true);
		} catch (XmlPullParserException | IOException | ErrnoException e) {
			Log.w(TAG, "writeToFile: Got exception:", e);
			// Clean up an unsuccessfully written file
			newFile.delete();
			mcr.setDiskWriteResult(false, false);
		}
	}

	private static final class SharedPreferencesThreadFactory implements ThreadFactory {
		@Override
		public Thread newThread(Runnable runnable) {
			Thread thread = Executors.defaultThreadFactory().newThread(runnable);
			thread.setName("SharedPreferences");
			return thread;
		}
	}
}
