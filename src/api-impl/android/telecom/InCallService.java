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
import android.bluetooth.BluetoothDevice;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.OutcomeReceiver;
import android.view.Surface;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;

/**
 * The screen of a phone app during a call. ATL has no Telecom service (see {@link ConnectionService}), so nothing
 * binds this service and there never is a call: AOSP's class as it is before Telecom gives it a phone.
 */
public abstract class InCallService extends Service {
	public static final String SERVICE_INTERFACE = "android.telecom.InCallService";

	@Override
	public IBinder onBind(Intent intent) {
		return null;
	}

	@Override
	public boolean onUnbind(Intent intent) {
		return false;
	}

	public final List<Call> getCalls() {
		return Collections.emptyList();
	}

	public final boolean canAddCall() {
		return false;
	}

	@Deprecated
	public final CallAudioState getCallAudioState() {
		return null;
	}

	public final void setMuted(boolean state) {}

	@Deprecated
	public final void setAudioRoute(int route) {}

	@Deprecated
	public final void requestBluetoothAudio(@NonNull BluetoothDevice bluetoothDevice) {}

	public final void requestCallEndpointChange(@NonNull CallEndpoint endpoint, @NonNull Executor executor, @NonNull OutcomeReceiver<Void, CallEndpointException> callback) {}

	public final CallEndpoint getCurrentCallEndpoint() {
		return null;
	}

	@Deprecated
	public void onCallAudioStateChanged(CallAudioState audioState) {}

	public void onCallEndpointChanged(@NonNull CallEndpoint callEndpoint) {}

	public void onAvailableCallEndpointsChanged(@NonNull List<CallEndpoint> availableEndpoints) {}

	public void onMuteStateChanged(boolean isMuted) {}

	public void onBringToForeground(boolean showDialpad) {}

	public void onCallAdded(Call call) {}

	public void onCallRemoved(Call call) {}

	public void onCanAddCallChanged(boolean canAddCall) {}

	public void onSilenceRinger() {}

	public void onConnectionEvent(Call call, String event, Bundle extras) {}

	public static abstract class VideoCall {
		public abstract void destroy();

				public abstract void registerCallback(VideoCall.Callback callback);

				public abstract void registerCallback(VideoCall.Callback callback, Handler handler);

				public abstract void unregisterCallback(VideoCall.Callback callback);

				public abstract void setCamera(String cameraId);

				public abstract void setPreviewSurface(Surface surface);

				public abstract void setDisplaySurface(Surface surface);

				public abstract void setDeviceOrientation(int rotation);

				public abstract void setZoom(float value);

				public abstract void sendSessionModifyRequest(VideoProfile requestProfile);

				public abstract void sendSessionModifyResponse(VideoProfile responseProfile);

				public abstract void requestCameraCapabilities();

				public abstract void requestCallDataUsage();

				public abstract void setPauseImage(Uri uri);

				public static abstract class Callback {
						public abstract void onSessionModifyRequestReceived(VideoProfile videoProfile);

						public abstract void onSessionModifyResponseReceived(int status,
					VideoProfile requestedProfile, VideoProfile responseProfile);

						public abstract void onCallSessionEvent(int event);

						public abstract void onPeerDimensionsChanged(int width, int height);

						public abstract void onVideoQualityChanged(int videoQuality);

						public abstract void onCallDataUsageChanged(long dataUsage);

						public abstract void onCameraCapabilitiesChanged(
					VideoProfile.CameraCapabilities cameraCapabilities);
		}
	}
}
