package android.media;

/* AOSP media/java/android/media/ToneGenerator.java with frameworks/av/media/libaudioclient/ToneGenerator.cpp: the same
 * tones (its table for the region CEPT), made here and played through an AudioTrack. */
public class ToneGenerator {
	// constants of API 36 that native code and reflection look up by name
	public static final int MAX_VOLUME = 100;
	public static final int MIN_VOLUME = 0;
	public static final int TONE_CDMA_ABBR_ALERT = 97;
	public static final int TONE_CDMA_ABBR_INTERCEPT = 37;
	public static final int TONE_CDMA_ABBR_REORDER = 39;
	public static final int TONE_CDMA_ALERT_AUTOREDIAL_LITE = 87;
	public static final int TONE_CDMA_ALERT_CALL_GUARD = 93;
	public static final int TONE_CDMA_ALERT_INCALL_LITE = 91;
	public static final int TONE_CDMA_ALERT_NETWORK_LITE = 86;
	public static final int TONE_CDMA_ANSWER = 42;
	public static final int TONE_CDMA_CALLDROP_LITE = 95;
	public static final int TONE_CDMA_CALL_SIGNAL_ISDN_INTERGROUP = 46;
	public static final int TONE_CDMA_CALL_SIGNAL_ISDN_NORMAL = 45;
	public static final int TONE_CDMA_CALL_SIGNAL_ISDN_PAT3 = 48;
	public static final int TONE_CDMA_CALL_SIGNAL_ISDN_PAT5 = 50;
	public static final int TONE_CDMA_CALL_SIGNAL_ISDN_PAT6 = 51;
	public static final int TONE_CDMA_CALL_SIGNAL_ISDN_PAT7 = 52;
	public static final int TONE_CDMA_CALL_SIGNAL_ISDN_PING_RING = 49;
	public static final int TONE_CDMA_CALL_SIGNAL_ISDN_SP_PRI = 47;
	public static final int TONE_CDMA_CONFIRM = 41;
	public static final int TONE_CDMA_DIAL_TONE_LITE = 34;
	public static final int TONE_CDMA_EMERGENCY_RINGBACK = 92;
	public static final int TONE_CDMA_HIGH_L = 53;
	public static final int TONE_CDMA_HIGH_PBX_L = 71;
	public static final int TONE_CDMA_HIGH_PBX_SLS = 80;
	public static final int TONE_CDMA_HIGH_PBX_SS = 74;
	public static final int TONE_CDMA_HIGH_PBX_SSL = 77;
	public static final int TONE_CDMA_HIGH_PBX_S_X4 = 83;
	public static final int TONE_CDMA_HIGH_SLS = 65;
	public static final int TONE_CDMA_HIGH_SS = 56;
	public static final int TONE_CDMA_HIGH_SSL = 59;
	public static final int TONE_CDMA_HIGH_SS_2 = 62;
	public static final int TONE_CDMA_HIGH_S_X4 = 68;
	public static final int TONE_CDMA_INTERCEPT = 36;
	public static final int TONE_CDMA_KEYPAD_VOLUME_KEY_LITE = 89;
	public static final int TONE_CDMA_LOW_L = 55;
	public static final int TONE_CDMA_LOW_PBX_L = 73;
	public static final int TONE_CDMA_LOW_PBX_SLS = 82;
	public static final int TONE_CDMA_LOW_PBX_SS = 76;
	public static final int TONE_CDMA_LOW_PBX_SSL = 79;
	public static final int TONE_CDMA_LOW_PBX_S_X4 = 85;
	public static final int TONE_CDMA_LOW_SLS = 67;
	public static final int TONE_CDMA_LOW_SS = 58;
	public static final int TONE_CDMA_LOW_SSL = 61;
	public static final int TONE_CDMA_LOW_SS_2 = 64;
	public static final int TONE_CDMA_LOW_S_X4 = 70;
	public static final int TONE_CDMA_MED_L = 54;
	public static final int TONE_CDMA_MED_PBX_L = 72;
	public static final int TONE_CDMA_MED_PBX_SLS = 81;
	public static final int TONE_CDMA_MED_PBX_SS = 75;
	public static final int TONE_CDMA_MED_PBX_SSL = 78;
	public static final int TONE_CDMA_MED_PBX_S_X4 = 84;
	public static final int TONE_CDMA_MED_SLS = 66;
	public static final int TONE_CDMA_MED_SS = 57;
	public static final int TONE_CDMA_MED_SSL = 60;
	public static final int TONE_CDMA_MED_SS_2 = 63;
	public static final int TONE_CDMA_MED_S_X4 = 69;
	public static final int TONE_CDMA_NETWORK_BUSY = 40;
	public static final int TONE_CDMA_NETWORK_BUSY_ONE_SHOT = 96;
	public static final int TONE_CDMA_NETWORK_CALLWAITING = 43;
	public static final int TONE_CDMA_NETWORK_USA_RINGBACK = 35;
	public static final int TONE_CDMA_ONE_MIN_BEEP = 88;
	public static final int TONE_CDMA_PIP = 44;
	public static final int TONE_CDMA_PRESSHOLDKEY_LITE = 90;
	public static final int TONE_CDMA_REORDER = 38;
	public static final int TONE_CDMA_SIGNAL_OFF = 98;
	public static final int TONE_CDMA_SOFT_ERROR_LITE = 94;
	public static final int TONE_DTMF_0 = 0;
	public static final int TONE_DTMF_1 = 1;
	public static final int TONE_DTMF_2 = 2;
	public static final int TONE_DTMF_3 = 3;
	public static final int TONE_DTMF_4 = 4;
	public static final int TONE_DTMF_5 = 5;
	public static final int TONE_DTMF_6 = 6;
	public static final int TONE_DTMF_7 = 7;
	public static final int TONE_DTMF_8 = 8;
	public static final int TONE_DTMF_9 = 9;
	public static final int TONE_DTMF_A = 12;
	public static final int TONE_DTMF_B = 13;
	public static final int TONE_DTMF_C = 14;
	public static final int TONE_DTMF_D = 15;
	public static final int TONE_DTMF_P = 11;
	public static final int TONE_DTMF_S = 10;
	public static final int TONE_PROP_ACK = 25;
	public static final int TONE_PROP_BEEP = 24;
	public static final int TONE_PROP_BEEP2 = 28;
	public static final int TONE_PROP_NACK = 26;
	public static final int TONE_PROP_PROMPT = 27;
	public static final int TONE_SUP_BUSY = 17;
	public static final int TONE_SUP_CALL_WAITING = 22;
	public static final int TONE_SUP_CONFIRM = 32;
	public static final int TONE_SUP_CONGESTION = 18;
	public static final int TONE_SUP_CONGESTION_ABBREV = 31;
	public static final int TONE_SUP_DIAL = 16;
	public static final int TONE_SUP_ERROR = 21;
	public static final int TONE_SUP_INTERCEPT = 29;
	public static final int TONE_SUP_INTERCEPT_ABBREV = 30;
	public static final int TONE_SUP_PIP = 33;
	public static final int TONE_SUP_RADIO_ACK = 19;
	public static final int TONE_SUP_RADIO_NOTAVAIL = 20;
	public static final int TONE_SUP_RINGTONE = 23;
	public static final int TONE_UNKNOWN = -1;

	/* one tone per constant: its segments, each with its length in ms (-1: no end), its frequencies in Hz (none: a pause)
	 * and, after a star, how often to go back to which segment; after the slash how often the whole is repeated and from
	 * which segment */
	private static final String[] TONES = {
		"-1:1336+941 / -1 0", // TONE_DTMF_0
		"-1:1209+697 / -1 0", // TONE_DTMF_1
		"-1:1336+697 / -1 0", // TONE_DTMF_2
		"-1:1477+697 / -1 0", // TONE_DTMF_3
		"-1:1209+770 / -1 0", // TONE_DTMF_4
		"-1:1336+770 / -1 0", // TONE_DTMF_5
		"-1:1477+770 / -1 0", // TONE_DTMF_6
		"-1:1209+852 / -1 0", // TONE_DTMF_7
		"-1:1336+852 / -1 0", // TONE_DTMF_8
		"-1:1477+852 / -1 0", // TONE_DTMF_9
		"-1:1209+941 / -1 0", // TONE_DTMF_S
		"-1:1477+941 / -1 0", // TONE_DTMF_P
		"-1:1633+697 / -1 0", // TONE_DTMF_A
		"-1:1633+770 / -1 0", // TONE_DTMF_B
		"-1:1633+852 / -1 0", // TONE_DTMF_C
		"-1:1633+941 / -1 0", // TONE_DTMF_D
		"-1:425 / -1 0", // TONE_SUP_DIAL
		"500:425 500 / -1 0", // TONE_SUP_BUSY
		"200:425 200 / -1 0", // TONE_SUP_CONGESTION
		"200:425 / 0 0", // TONE_SUP_RADIO_ACK
		"200:425 200 / 2 0", // TONE_SUP_RADIO_NOTAVAIL
		"330:950+1400+1800 1000 / -1 0", // TONE_SUP_ERROR
		"200:425 600 200:425 3000 / -1 0", // TONE_SUP_CALL_WAITING
		"1000:425 4000 / -1 0", // TONE_SUP_RINGTONE
		"40:400+1200 / 0 0", // TONE_PROP_BEEP
		"100:1200 100 / 1 0", // TONE_PROP_ACK
		"400:300+400+500 / 0 0", // TONE_PROP_NACK
		"200:400+1200 / 0 0", // TONE_PROP_PROMPT
		"40:400+1200 200 40:400+1200 / 0 0", // TONE_PROP_BEEP2
		"250:440 250:620 / -1 0", // TONE_SUP_INTERCEPT
		"250:440 250:620 / 7 0", // TONE_SUP_INTERCEPT_ABBREV
		"250:480+620 250 / 7 0", // TONE_SUP_CONGESTION_ABBREV
		"100:350+440 100 / 2 0", // TONE_SUP_CONFIRM
		"100:480 100 / 3 0", // TONE_SUP_PIP
		"-1:425 / -1 0", // TONE_CDMA_DIAL_TONE_LITE
		"2000:440+480 4000 / -1 0", // TONE_CDMA_NETWORK_USA_RINGBACK
		"250:440 250:620 / -1 0", // TONE_CDMA_INTERCEPT
		"250:440 250:620 / 0 0", // TONE_CDMA_ABBR_INTERCEPT
		"250:440 250:620 / -1 0", // TONE_CDMA_REORDER
		"250:480+620 250 / 7 0", // TONE_CDMA_ABBR_REORDER
		"500:480+620 500 / -1 0", // TONE_CDMA_NETWORK_BUSY
		"100:350+440 100 / 2 0", // TONE_CDMA_CONFIRM
		"500:660+1000 / 0 0", // TONE_CDMA_ANSWER
		"300:440 / 0 0", // TONE_CDMA_NETWORK_CALLWAITING
		"100:480 100 / 3 0", // TONE_CDMA_PIP
		"32:2091 64:2556*19@0 32:2091 48:2556 4000 / 0 0", // TONE_CDMA_CALL_SIGNAL_ISDN_NORMAL
		"32:2091 64:2556*7@0 32:2091 400 32:2091 64:2556*7@4 32:2091 4000 / 0 0", // TONE_CDMA_CALL_SIGNAL_ISDN_INTERGROUP
		"32:2091 64:2556*3@0 16:2091 200 32:2091 64:2556*3@4 16:2091 200 / 0 0", // TONE_CDMA_CALL_SIGNAL_ISDN_SP_PRI
		" / 0 0", // TONE_CDMA_CALL_SIGNAL_ISDN_PAT3
		"32:2091 64:2556*4@0 20:2091 / 0 0", // TONE_CDMA_CALL_SIGNAL_ISDN_PING_RING
		" / 0 0", // TONE_CDMA_CALL_SIGNAL_ISDN_PAT5
		" / 0 0", // TONE_CDMA_CALL_SIGNAL_ISDN_PAT6
		" / 0 0", // TONE_CDMA_CALL_SIGNAL_ISDN_PAT7
		"25:3700 25:4000*39@0 4000 / -1 0", // TONE_CDMA_HIGH_L
		"25:2600 25:2900*39@0 4000 / -1 0", // TONE_CDMA_MED_L
		"25:1300 25:1450*39@0 4000 / -1 0", // TONE_CDMA_LOW_L
		"25:3700 25:4000*15@0 400 / -1 0", // TONE_CDMA_HIGH_SS
		"25:2600 25:2900*15@0 400 / -1 0", // TONE_CDMA_MED_SS
		"25:1300 25:1450*15@0 400 / -1 0", // TONE_CDMA_LOW_SS
		"25:3700 25:4000*7@0 200 25:3700 25:4000*7@3 200 25:3700 25:4000*15@6 4000 / -1 0", // TONE_CDMA_HIGH_SSL
		"25:2600 25:2900*7@0 200 25:2600 25:2900*7@3 200 25:2600 25:2900*15@6 4000 / -1 0", // TONE_CDMA_MED_SSL
		"25:1300 25:1450*7@0 200 25:1300 25:1450*7@3 200 25:1300 25:1450*15@6 4000 / -1 0", // TONE_CDMA_LOW_SSL
		"25:3700 25:4000*19@0 1000 25:3700 25:4000*19@3 3000 / -1 0", // TONE_CDMA_HIGH_SS_2
		"25:2600 25:2900*19@0 1000 25:2600 25:2900*19@3 3000 / -1 0", // TONE_CDMA_MED_SS_2
		"25:1300 25:1450*19@0 1000 25:1300 25:1450*19@3 3000 / -1 0", // TONE_CDMA_LOW_SS_2
		"25:3700 25:4000*9@0 500 25:3700 25:4000*19@3 500 25:3700 25:4000*9@6 3000 / -1 0", // TONE_CDMA_HIGH_SLS
		"25:2600 25:2900*9@0 500 25:2600 25:2900*19@3 500 25:2600 25:2900*9@6 3000 / -1 0", // TONE_CDMA_MED_SLS
		"25:1300 25:1450*9@0 500 25:1300 25:1450*19@3 500 25:1300 25:1450*9@6 3000 / -1 0", // TONE_CDMA_LOW_SLS
		"25:3700 25:4000*9@0 500 25:3700 25:4000*9@3 500 25:3700 25:4000*9@6 500 25:3700 25:4000*9@9 2500 / -1 0", // TONE_CDMA_HIGH_S_X4
		"25:2600 25:2900*9@0 500 25:2600 25:2900*9@3 500 25:2600 25:2900*9@6 500 25:2600 25:2900*9@9 2500 / -1 0", // TONE_CDMA_MED_S_X4
		"25:1300 25:1450*9@0 500 25:1300 25:1450*9@3 500 25:1300 25:1450*9@6 500 25:1300 25:1450*9@9 2500 / -1 0", // TONE_CDMA_LOW_S_X4
		"25:3700 25:4000*19@0 2000 / -1 0", // TONE_CDMA_HIGH_PBX_L
		"25:2600 25:2900*19@0 2000 / -1 0", // TONE_CDMA_MED_PBX_L
		"25:1300 25:1450*19@0 2000 / -1 0", // TONE_CDMA_LOW_PBX_L
		"25:3700 25:4000*7@0 200 25:3700 25:4000*7@3 2000 / -1 0", // TONE_CDMA_HIGH_PBX_SS
		"25:2600 25:2900*7@0 200 25:2600 25:2900*7@3 2000 / -1 0", // TONE_CDMA_MED_PBX_SS
		"25:1300 25:1450*7@0 200 25:1300 25:1450*7@3 2000 / -1 0", // TONE_CDMA_LOW_PBX_SS
		"25:3700 25:4000*7@0 200 25:3700 25:4000*7@3 200 25:3700 25:4000*15@6 1000 / -1 0", // TONE_CDMA_HIGH_PBX_SSL
		"25:2600 25:2900*7@0 200 25:2600 25:2900*7@3 200 25:2600 25:2900*15@6 1000 / -1 0", // TONE_CDMA_MED_PBX_SSL
		"25:1300 25:1450*7@0 200 25:1300 25:1450*7@3 200 25:1300 25:1450*15@6 1000 / -1 0", // TONE_CDMA_LOW_PBX_SSL
		"25:3700 25:4000*7@0 200 25:3700 25:4000*15@3 200 25:3700 25:4000*7@6 1000 / -1 0", // TONE_CDMA_HIGH_PBX_SLS
		"25:2600 25:2900*7@0 200 25:2600 25:2900*15@3 200 25:2600 25:2900*7@6 1000 / -1 0", // TONE_CDMA_MED_PBX_SLS
		"25:1300 25:1450*7@0 200 25:1300 25:1450*15@3 200 25:1300 25:1450*7@6 1000 / -1 0", // TONE_CDMA_LOW_PBX_SLS
		"25:3700 25:4000*7@0 200 25:3700 25:4000*7@3 200 25:3700 25:4000*7@6 200 25:3700 25:4000*7@9 800 / -1 0", // TONE_CDMA_HIGH_PBX_S_X4
		"25:2600 25:2900*7@0 200 25:2600 25:2900*7@3 200 25:2600 25:2900*7@6 200 25:2600 25:2900*7@9 800 / -1 0", // TONE_CDMA_MED_PBX_S_X4
		"25:1300 25:1450*7@0 200 25:1300 25:1450*7@3 200 25:1300 25:1450*7@6 200 25:1300 25:1450*7@9 800 / -1 0", // TONE_CDMA_LOW_PBX_S_X4
		"62:1109 62:784 62:740 62:622 62:1109 / 0 0", // TONE_CDMA_ALERT_NETWORK_LITE
		"62:1245 62:659*2@0 62:1245 / 0 0", // TONE_CDMA_ALERT_AUTOREDIAL_LITE
		"400:1150+770 / 0 0", // TONE_CDMA_ONE_MIN_BEEP
		"120:941+1477 / 0 0", // TONE_CDMA_KEYPAD_VOLUME_KEY_LITE
		"375:587 125:1175 / 0 0", // TONE_CDMA_PRESSHOLDKEY_LITE
		"62:587 62:784 62:831 62:784 62:1109 62:784 62:831 62:784 / 0 0", // TONE_CDMA_ALERT_INCALL_LITE
		"125:941 10*2@0 4990 / -1 0", // TONE_CDMA_EMERGENCY_RINGBACK
		"125:1319 125 / 2 0", // TONE_CDMA_ALERT_CALL_GUARD
		"125:1047 125:370 / 0 0", // TONE_CDMA_SOFT_ERROR_LITE
		"125:1480 125:1397 125:784 / 0 0", // TONE_CDMA_CALLDROP_LITE
		"500:425 500 / 0 0", // TONE_CDMA_NETWORK_BUSY_ONE_SHOT
		"400:1150+770 / 0 0", // TONE_CDMA_ABBR_ALERT
		" / 0 0", // TONE_CDMA_SIGNAL_OFF
	};

	private static final int SAMPLE_RATE = 48000;
	private static final int BLOCK = SAMPLE_RATE / 100; // samples written at once, and those of a fade
	private static final int BUFFER_BLOCKS = 6;
	private static final int IDLE_MS = 5000; // the thread and the track go after this long without a tone

	private static class Tone {
		int[] durations;
		int[][] frequencies;
		int[] loopCount;
		int[] loopTo;
		int repeatCount;
		int repeatFrom;
		long maxSamples; // -1: until it ends or is stopped

		Tone(String description, int durationMs) {
			String[] parts = description.split(" / ");
			String[] segments = parts[0].split(" ");
			durations = new int[segments.length];
			frequencies = new int[segments.length][];
			loopCount = new int[segments.length];
			loopTo = new int[segments.length];
			for (int i = 0; i < segments.length; i++) {
				String segment = segments[i];
				int star = segment.indexOf('*');
				if (star >= 0) {
					int at = segment.indexOf('@');
					loopCount[i] = Integer.parseInt(segment.substring(star + 1, at));
					loopTo[i] = Integer.parseInt(segment.substring(at + 1));
					segment = segment.substring(0, star);
				}
				int colon = segment.indexOf(':');
				durations[i] = Integer.parseInt(colon < 0 ? segment : segment.substring(0, colon));
				String[] waves = colon < 0 ? new String[0] : segment.substring(colon + 1).split("\\+");
				frequencies[i] = new int[waves.length];
				for (int w = 0; w < waves.length; w++)
					frequencies[i][w] = Integer.parseInt(waves[w]);
			}
			String[] repeat = parts[1].split(" ");
			repeatCount = Integer.parseInt(repeat[0]);
			repeatFrom = Integer.parseInt(repeat[1]);
			maxSamples = durationMs < 0 ? -1 : (long)durationMs * SAMPLE_RATE / 1000;
		}
	}

	private final Object mLock = new Object();
	private final int mStreamType;
	private final float mGain;
	private final int mSession = AudioManager.newAudioSessionId();
	private Tone mTone; // to be played; null: silence
	private Thread mThread;
	private boolean mReleased;

	public ToneGenerator(int streamType, int volume) {
		mStreamType = streamType;
		volume = Math.max(MIN_VOLUME, Math.min(volume, MAX_VOLUME));
		mGain = volume == 0 ? 0.f : (float)Math.pow(10, (volume - 100) * 0.5 / 20); // AudioSystem::linearToLog()
	}

	/* a tone that is still playing ends with the new one */
	public boolean startTone(int toneType, int durationMs) {
		if (toneType < 0 || toneType >= TONES.length)
			return false;
		if (TONES[toneType].startsWith(" ")) { // a tone without segments: silence
			stopTone();
			return true;
		}
		Tone tone = new Tone(TONES[toneType], durationMs);
		synchronized (mLock) {
			if (mReleased)
				return false;
			mTone = tone;
			if (mThread == null) {
				mThread = new Thread(this::run, "ToneGenerator");
				mThread.setDaemon(true);
				mThread.start();
			}
			mLock.notifyAll();
		}
		return true;
	}

	public boolean startTone(int toneType) {
		return startTone(toneType, -1);
	}

	public void stopTone() {
		synchronized (mLock) {
			mTone = null;
		}
	}

	public void release() {
		synchronized (mLock) {
			mTone = null;
			mReleased = true;
			mLock.notifyAll();
		}
	}

	@Override
	protected void finalize() {
		release();
	}

	public final int getAudioSessionId() {
		return mSession;
	}

	private void run() {
		AudioTrack track = new AudioTrack(mStreamType, SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
		                                  BUFFER_BLOCKS * BLOCK * 2, AudioTrack.MODE_STREAM, mSession);
		try {
			while (true) {
				Tone tone;
				synchronized (mLock) {
					long end = android.os.SystemClock.uptimeMillis() + IDLE_MS, left = IDLE_MS;
					while (mTone == null && !mReleased && left > 0) {
						try {
							mLock.wait(left);
						} catch (InterruptedException e) {
							// the time that is left counts
						}
						left = end - android.os.SystemClock.uptimeMillis();
					}
					tone = mTone;
					if (tone == null) {
						mThread = null; // the next startTone() makes a new one
						return;
					}
				}
				track.play();
				play(track, tone);
				short[] silence = new short[BLOCK]; // a short tone does not fill the buffer, and a player waits for that
				for (int i = 0; i < BUFFER_BLOCKS && !changed(tone); i++)
					track.write(silence, 0, BLOCK);
				synchronized (mLock) {
					if (mTone == tone)
						mTone = null;
				}
				track.stop();
			}
		} finally {
			track.release();
		}
	}

	private boolean changed(Tone tone) {
		synchronized (mLock) {
			return mTone != tone;
		}
	}

	/* until the tone is over, stopped or replaced by another */
	private void play(AudioTrack track, Tone tone) {
		int segment = 0, loops = 0, repeats = 0;
		long total = 0;
		while (true) {
			long length = tone.durations[segment] < 0 ? Long.MAX_VALUE : (long)tone.durations[segment] * SAMPLE_RATE / 1000;
			if (tone.maxSamples >= 0)
				length = Math.min(length, tone.maxSamples - total);
			if (!playSegment(track, tone, tone.frequencies[segment], length))
				return;
			total += length;
			if (tone.maxSamples >= 0 && total >= tone.maxSamples)
				return;
			if (tone.loopCount[segment] > 0 && loops < tone.loopCount[segment]) {
				segment = tone.loopTo[segment];
				loops++;
				continue;
			}
			if (tone.loopCount[segment] > 0)
				loops = 0;
			if (++segment == tone.durations.length) {
				repeats++;
				if (tone.repeatCount >= 0 && repeats > tone.repeatCount)
					return;
				segment = tone.repeatFrom;
			}
		}
	}

	/* its sine waves, faded in and out; false if the tone was stopped meanwhile */
	private boolean playSegment(AudioTrack track, Tone tone, int[] frequencies, long length) {
		short[] block = new short[BLOCK];
		int fade = (int)Math.min(BLOCK / 2, length / 2);
		float gain = frequencies.length == 0 ? 0.f : 0.9f * mGain * 32767 / frequencies.length; // TONEGEN_GAIN
		boolean stopping = false;
		for (long position = 0; position < length && !stopping; position += BLOCK) {
			stopping = changed(tone);
			int count = (int)Math.min(BLOCK, length - position);
			for (int i = 0; i < count; i++) {
				long at = position + i;
				double sum = 0;
				for (int frequency : frequencies)
					sum += Math.sin(2 * Math.PI * ((at * frequency) % SAMPLE_RATE) / SAMPLE_RATE);
				float level = gain;
				if (at < fade)
					level *= (float)at / fade;
				if (length - at <= fade)
					level *= (float)(length - at - 1) / fade;
				if (stopping)
					level *= (float)(count - i - 1) / count;
				block[i] = (short)(sum * level);
			}
			if (track.write(block, 0, count) < 0)
				return false;
		}
		return !stopping;
	}
}
