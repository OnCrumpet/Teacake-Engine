/*
 * Copyright 2019 The Android Open Source Project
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

package android.content.rollback;

import android.content.pm.VersionedPackage;
import java.util.List;

/** @hide see RollbackManager, which never gives one */
public final class RollbackInfo {
	private final int mRollbackId;
	private final List<PackageRollbackInfo> mPackages;
	private final List<VersionedPackage> mCausePackages;
	private final boolean mIsStaged;
	private final int mCommittedSessionId;

	public RollbackInfo(int rollbackId, List<PackageRollbackInfo> packages, boolean isStaged,
	                    List<VersionedPackage> causePackages, int committedSessionId) {
		mRollbackId = rollbackId;
		mPackages = packages;
		mIsStaged = isStaged;
		mCausePackages = causePackages;
		mCommittedSessionId = committedSessionId;
	}

	public int getRollbackId() { return mRollbackId; }

	public List<PackageRollbackInfo> getPackages() { return mPackages; }

	public boolean isStaged() { return mIsStaged; }

	public int getCommittedSessionId() { return mCommittedSessionId; }

	public List<VersionedPackage> getCausePackages() { return mCausePackages; }
}
