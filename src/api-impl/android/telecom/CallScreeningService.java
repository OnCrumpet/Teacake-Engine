/*
 * Copyright (C) 2013 The Android Open Source Project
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

package android.telecom;

import android.annotation.NonNull;
import android.app.Service;
import android.content.Intent;
import android.os.IBinder;

/**
 * Lets an app decide on incoming calls. ATL has no Telecom service (see {@link ConnectionService}), so nothing binds this
 * service and no call is screened.
 */
public abstract class CallScreeningService extends Service {
	public static final String SERVICE_INTERFACE = "android.telecom.CallScreeningService";

	@Override
	public IBinder onBind(Intent intent) {
		return null;
	}

	@Override
	public boolean onUnbind(Intent intent) {
		return false;
	}

	public abstract void onScreenCall(@NonNull Call.Details callDetails);

	public final void respondToCall(@NonNull Call.Details callDetails, @NonNull CallResponse response) {}

	public static class CallResponse {
		// constants of API 36 that native code and reflection look up by name
		public static final int CALL_COMPOSER_ATTACHMENT_LOCATION = 2;
		public static final int CALL_COMPOSER_ATTACHMENT_PICTURE = 1;
		public static final int CALL_COMPOSER_ATTACHMENT_PRIORITY = 8;
		public static final int CALL_COMPOSER_ATTACHMENT_SUBJECT = 4;

		private final Builder values;

		private CallResponse(Builder values) {
			if (!values.disallowCall && (values.rejectCall || values.skipCallLog || values.skipNotification))
				throw new IllegalStateException("Invalid response state for allowed call.");
			this.values = values;
		}

		public boolean getDisallowCall() {
			return values.disallowCall;
		}

		public boolean getRejectCall() {
			return values.rejectCall;
		}

		public boolean getSilenceCall() {
			return values.silenceCall;
		}

		public boolean getSkipCallLog() {
			return values.skipCallLog;
		}

		public boolean getSkipNotification() {
			return values.skipNotification;
		}

		public static class Builder {
			private boolean disallowCall, rejectCall, silenceCall, skipCallLog, skipNotification;

			public Builder setDisallowCall(boolean shouldDisallowCall) {
				disallowCall = shouldDisallowCall;
				return this;
			}

			public Builder setRejectCall(boolean shouldRejectCall) {
				rejectCall = shouldRejectCall;
				return this;
			}

			public Builder setSilenceCall(boolean shouldSilenceCall) {
				silenceCall = shouldSilenceCall;
				return this;
			}

			public Builder setSkipCallLog(boolean shouldSkipCallLog) {
				skipCallLog = shouldSkipCallLog;
				return this;
			}

			public Builder setSkipNotification(boolean shouldSkipNotification) {
				skipNotification = shouldSkipNotification;
				return this;
			}

			public CallResponse build() {
				Builder copy = new Builder();
				copy.disallowCall = disallowCall;
				copy.rejectCall = rejectCall;
				copy.silenceCall = silenceCall;
				copy.skipCallLog = skipCallLog;
				copy.skipNotification = skipNotification;
				return new CallResponse(copy);
			}
		}
	}
}
