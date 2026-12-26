package android.media;

/* Android's hidden class for its sound service, whose name and functions the native code of video players knows (Nova
 * Video Player's engine looks up getOutputLatency()) */
public class AudioSystem {
	public static final int STREAM_DEFAULT = -1;
	public static final int STREAM_VOICE_CALL = 0;
	public static final int STREAM_SYSTEM = 1;
	public static final int STREAM_RING = 2;
	public static final int STREAM_MUSIC = 3;
	public static final int STREAM_ALARM = 4;
	public static final int STREAM_NOTIFICATION = 5;

	private AudioSystem() {}

	/** @return the latency of the output in milliseconds */
	public static int getOutputLatency(int stream) {
		return AudioManager.OUTPUT_LATENCY_MS;
	}

	public static int getPrimaryOutputSamplingRate() {
		return Integer.parseInt(AudioManager.OUTPUT_SAMPLE_RATE);
	}

	public static int getPrimaryOutputFrameCount() {
		return Integer.parseInt(AudioManager.OUTPUT_FRAMES_PER_BUFFER);
	}
}
