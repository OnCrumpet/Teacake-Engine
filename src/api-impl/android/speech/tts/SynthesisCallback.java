package android.speech.tts;

/** AOSP frameworks/base core/java/android/speech/tts/SynthesisCallback.java: where a speech engine puts its sound */
public interface SynthesisCallback {
	public int getMaxBufferSize();

	public int start(int sampleRateInHz, int audioFormat, int channelCount);

	public int audioAvailable(byte[] buffer, int offset, int length);

	public int done();

	public void error();

	public void error(int errorCode);

	public boolean hasStarted();

	public boolean hasFinished();

	default void rangeStart(int markerInFrames, int start, int end) {}
}
