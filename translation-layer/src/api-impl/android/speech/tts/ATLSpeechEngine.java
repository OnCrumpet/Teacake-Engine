package android.speech.tts;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.media.AudioFormat;
import android.os.IBinder;
import android.util.Log;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The speech engine that comes along: the program espeak-ng, which works without the internet, as a service of Android's
 * own speech framework. It runs in the app's process, and the program only while it speaks, so an app that does not
 * speak pays nothing for it.
 */
public class ATLSpeechEngine extends TextToSpeechService {
	private static final String TAG = "TextToSpeech";
	private static final int HEADER = 44; /* of a WAV file */
	static final int ICON = android.R.drawable.ic_lock_silent_mode_off;

	private static ATLSpeechEngine instance;

	private Process process;
	private boolean stopped;

	static boolean is(String engine) {
		return ATLVoices.ENGINE.equals(engine) && ATLVoices.program() != null;
	}

	/** what Context.bindService() gives for the engine of another app */
	static synchronized IBinder bind(Context context) {
		if (instance == null) {
			instance = new ATLSpeechEngine();
			instance.attachBaseContext(context.getApplicationContext() != null ? context.getApplicationContext() : context);
			instance.onCreate();
		}
		return instance.onBind(new Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE));
	}

	static ComponentName name() {
		return new ComponentName(ATLVoices.ENGINE, ATLSpeechEngine.class.getName());
	}

	private static Locale locale(String lang, String country, String variant) {
		return new Locale(lang != null ? lang : "", country != null ? country : "", variant != null ? variant : "");
	}

	private static Voice defaultVoice() {
		Voice voice = ATLVoices.find(Locale.getDefault());
		return voice != null ? voice : ATLVoices.find(Locale.US);
	}

	@Override
	protected int onIsLanguageAvailable(String lang, String country, String variant) {
		return ATLVoices.availability(locale(lang, country, variant));
	}

	@Override
	protected String[] onGetLanguage() {
		Voice voice = defaultVoice();
		return voice == null ? new String[] {"", "", ""}
		                     : new String[] {ATLVoices.iso3Language(voice.getLocale()), ATLVoices.iso3Country(voice.getLocale()), ""};
	}

	@Override
	protected int onLoadLanguage(String lang, String country, String variant) {
		return onIsLanguageAvailable(lang, country, variant);
	}

	@Override
	public List<Voice> onGetVoices() {
		return ATLVoices.all();
	}

	private static Voice voice(String name) {
		for (Voice voice : ATLVoices.all()) {
			if (voice.getName().equals(name))
				return voice;
		}
		return null;
	}

	@Override
	public int onIsValidVoiceName(String name) {
		return voice(name) != null ? TextToSpeech.SUCCESS : TextToSpeech.ERROR;
	}

	@Override
	public int onLoadVoice(String name) {
		return onIsValidVoiceName(name);
	}

	/* The language that an app hears of before it chose one is the system's; where that is not spoken, it is English */
	@Override
	public String onGetDefaultVoiceNameFor(String lang, String country, String variant) {
		Voice voice = ATLVoices.find(locale(lang, country, variant));
		if (voice == null)
			voice = defaultVoice();
		return voice == null ? null : voice.getName();
	}

	@Override
	protected synchronized void onStop() {
		stopped = true;
		if (process != null)
			process.destroy();
	}

	private synchronized boolean isStopped() {
		return stopped;
	}

	private static int clamp(int value, int low, int high) {
		return Math.max(low, Math.min(high, value));
	}

	@Override
	protected void onSynthesizeText(SynthesisRequest request, SynthesisCallback callback) {
		Voice voice = voice(request.getVoiceName());
		if (voice == null)
			voice = ATLVoices.find(locale(request.getLanguage(), request.getCountry(), request.getVariant()));
		if (voice == null)
			voice = defaultVoice();
		if (voice == null) {
			callback.error(TextToSpeech.ERROR_NOT_INSTALLED_YET);
			return;
		}
		synchronized (this) {
			stopped = false;
		}
		try {
			speak(request, voice, callback);
		} catch (IOException e) {
			if (!isStopped()) {
				Log.w(TAG, "speaking failed", e);
				callback.error();
			}
		}
	}

	private void speak(SynthesisRequest request, Voice voice, SynthesisCallback callback) throws IOException {
		/* espeak-ng: 175 words a minute and a pitch of 50 are its normal voice */
		String rate = String.valueOf(clamp(175 * request.getSpeechRate() / 100, 80, 900));
		String pitch = String.valueOf(clamp(50 * request.getPitch() / 100, 0, 99));
		Process p = ATLVoices.command("-v", voice.getName(), "-s", rate, "-p", pitch, "-b", "1", "--stdin", "--stdout").start();
		synchronized (this) {
			process = p;
			if (stopped)
				p.destroy();
		}
		try {
			p.getErrorStream().close();
			OutputStream text = p.getOutputStream();
			text.write(request.getCharSequenceText().toString().getBytes("UTF-8"));
			text.close();
			InputStream sound = p.getInputStream();
			byte[] header = new byte[HEADER];
			if (ATLVoices.readFully(sound, header) < HEADER) { // nothing to say
				if (!isStopped())
					callback.start(22050, AudioFormat.ENCODING_PCM_16BIT, 1);
				callback.done();
				return;
			}
			int hz = (header[24] & 0xff) | (header[25] & 0xff) << 8 | (header[26] & 0xff) << 16;
			if (callback.start(hz, AudioFormat.ENCODING_PCM_16BIT, 1) != TextToSpeech.SUCCESS)
				return;
			byte[] data = new byte[Math.min(callback.getMaxBufferSize(), hz / 5) & ~1];
			int n;
			while (!isStopped() && (n = ATLVoices.readFully(sound, data) & ~1) > 0) {
				if (callback.audioAvailable(data, 0, n) != TextToSpeech.SUCCESS)
					return;
			}
			callback.done();
		} finally {
			p.destroy();
			synchronized (this) {
				process = null;
			}
		}
	}

	/** what the engine's activity for Engine.ACTION_CHECK_TTS_DATA answers: the languages as «eng-USA»
	 * @hide */
	public static Intent checkTtsData() {
		ArrayList<String> available = new ArrayList<>();
		for (Voice voice : ATLVoices.all()) {
			String country = ATLVoices.iso3Country(voice.getLocale());
			String name = ATLVoices.iso3Language(voice.getLocale()) + (country.isEmpty() ? "" : "-" + country);
			if (!available.contains(name))
				available.add(name);
		}
		return new Intent().putStringArrayListExtra(TextToSpeech.Engine.EXTRA_AVAILABLE_VOICES, available)
		           .putStringArrayListExtra(TextToSpeech.Engine.EXTRA_UNAVAILABLE_VOICES, new ArrayList<String>());
	}
}
