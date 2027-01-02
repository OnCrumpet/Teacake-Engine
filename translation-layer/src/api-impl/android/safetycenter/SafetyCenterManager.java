/*
 * Copyright 2021 The Android Open Source Project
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

package android.safetycenter;

/* AOSP's page "Security & privacy" of the Settings app, which this computer does not have. Apps ask first whether it
 * is on (Google's Play Store after each installed app), so what they would report to it is left out. */
public final class SafetyCenterManager {
	public boolean isSafetyCenterEnabled() {
		return false;
	}
}
