package android.speech.tts;

/* AOSP UtteranceProgressListener; its methods are called on the thread of ATLSpeaker, as AOSP's come on a binder thread */
public abstract class UtteranceProgressListener {
	public abstract void onStart(String utteranceId);

	public abstract void onDone(String utteranceId);

	@Deprecated
	public abstract void onError(String utteranceId);

	public void onError(String utteranceId, int errorCode) {
		onError(utteranceId);
	}

	public void onStop(String utteranceId, boolean interrupted) {}

	public void onBeginSynthesis(String utteranceId, int sampleRateInHz, int audioFormat, int channelCount) {}

	public void onAudioAvailable(String utteranceId, byte[] audio) {}

	public void onRangeStart(String utteranceId, int start, int end, int frame) {
		onUtteranceRangeStart(utteranceId, start, end);
	}

	@Deprecated
	public void onUtteranceRangeStart(String utteranceId, int start, int end) {}

	/* AOSP: the old listener hears of the end only, also of one by an error or by stop() */
	static UtteranceProgressListener from(final TextToSpeech.OnUtteranceCompletedListener listener) {
		if (listener == null)
			return null;
		return new UtteranceProgressListener() {
			@Override
			public synchronized void onDone(String utteranceId) {
				listener.onUtteranceCompleted(utteranceId);
			}

			@Override
			public void onError(String utteranceId) {
				listener.onUtteranceCompleted(utteranceId);
			}

			@Override
			public void onStart(String utteranceId) {}

			@Override
			public void onStop(String utteranceId, boolean interrupted) {
				listener.onUtteranceCompleted(utteranceId);
			}
		};
	}
}
