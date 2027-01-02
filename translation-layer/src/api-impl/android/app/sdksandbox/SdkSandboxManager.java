/*
 * Copyright 2017 The Android Open Source Project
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

package android.app.sdksandbox;

/* AOSP's SdkSandboxManager (Privacy Sandbox), without a sandbox: it says so, as on a phone that has it switched off. */
public final class SdkSandboxManager {
	public static final int SDK_SANDBOX_STATE_DISABLED = 0;
	public static final int SDK_SANDBOX_STATE_ENABLED_PROCESS_ISOLATION = 2;
	public static final String SDK_SANDBOX_SERVICE = "sdk_sandbox";

	private SdkSandboxManager() {}

	public static int getSdkSandboxState() {
		return SDK_SANDBOX_STATE_DISABLED;
	}
}
