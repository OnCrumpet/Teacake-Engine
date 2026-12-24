package android.speech.tts;

public class UtteranceProgressListener {

	/* AOSP: called by the engine; ATL has none installed (TextToSpeech), so nothing calls them. onStart(), onDone() and
	 * onError(String) are abstract there, every app has them */
	public void onError(String utteranceId, int errorCode) {}

	public void onStop(String utteranceId, boolean interrupted) {}

	public void onBeginSynthesis(String utteranceId, int sampleRateInHz, int audioFormat, int channelCount) {}

	public void onAudioAvailable(String utteranceId, byte[] audio) {}

	public void onRangeStart(String utteranceId, int start, int end, int frame) {}
}
