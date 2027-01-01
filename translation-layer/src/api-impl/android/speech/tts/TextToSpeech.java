package android.speech.tts;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

public class TextToSpeech {
	// constants of API 36 that native code and reflection look up by name
	public static final String ACTION_TTS_QUEUE_PROCESSING_COMPLETED = "android.speech.tts.TTS_QUEUE_PROCESSING_COMPLETED";
	public static final int ERROR_INVALID_REQUEST = -8;
	public static final int ERROR_NETWORK = -6;
	public static final int ERROR_NETWORK_TIMEOUT = -7;
	public static final int ERROR_NOT_INSTALLED_YET = -9;
	public static final int ERROR_OUTPUT = -5;
	public static final int ERROR_SERVICE = -4;
	public static final int ERROR_SYNTHESIS = -3;
	public static final int STOPPED = -2;

	public static final int ERROR = -1;

	private final Context mContext;
	private final java.util.Map<String, android.net.Uri> mEarcons = new java.util.HashMap<>();
	private final java.util.Map<String, android.net.Uri> mSounds = new java.util.HashMap<>(); // addSpeech()
	private final ATLSpeaker mSpeaker;
	private volatile boolean mReady;
	private volatile Voice mVoice;

	public TextToSpeech(Context context, TextToSpeech.OnInitListener listener) {
		this(context, listener, null);
	}

	/* AOSP TextToSpeech(Context, OnInitListener, String engine) binds to the engine and calls onInit() on the main
	 * thread; ATL has the one engine (ATLVoices), whose voices are looked up first */
	public TextToSpeech(Context context, TextToSpeech.OnInitListener listener, String engine) {
		mContext = context;
		mSpeaker = new ATLSpeaker(context);
		new Thread(() -> {
			mVoice = getDefaultVoiceOfEngine();
			new Handler(Looper.getMainLooper()).post(() -> {
				mReady = mVoice != null && !mShutdown;
				if (listener != null)
					listener.onInit(mReady ? SUCCESS : ERROR);
			});
		}, "TextToSpeech.init").start();
	}

	private static Voice getDefaultVoiceOfEngine() {
		Voice voice = ATLVoices.find(java.util.Locale.getDefault());
		return voice != null ? voice : ATLVoices.find(java.util.Locale.US);
	}

	/* AOSP UtteranceProgressListener.from() */
	@Deprecated
	public int setOnUtteranceCompletedListener(TextToSpeech.OnUtteranceCompletedListener listener) {
		mSpeaker.setListener(UtteranceProgressListener.from(listener));
		return SUCCESS;
	}

	public int setOnUtteranceProgressListener(UtteranceProgressListener listener) {
		mSpeaker.setListener(listener);
		return SUCCESS;
	}

	private volatile boolean mShutdown;

	/* AOSP TextToSpeech.shutdown() */
	public void shutdown() {
		mShutdown = true;
		mReady = false;
		mSpeaker.stop();
	}

	/* AOSP TextToSpeech results and queue modes */
	public static final int SUCCESS = 0;
	public static final int QUEUE_FLUSH = 0;
	public static final int QUEUE_ADD = 1;
	public static final int LANG_COUNTRY_VAR_AVAILABLE = 2;
	public static final int LANG_COUNTRY_AVAILABLE = 1;
	public static final int LANG_AVAILABLE = 0;
	public static final int LANG_MISSING_DATA = -1;
	public static final int LANG_NOT_SUPPORTED = -2;

	/* the error result of AOSP runAction() before onInit(), after shutdown() and without an engine */
	private boolean ready(String method) {
		if (!mReady)
			android.util.Log.w("TextToSpeech", method + " failed: not bound to TTS engine");
		return mReady;
	}

	/* AOSP TextToSpeech.setLanguage() */
	public int setLanguage(final java.util.Locale loc) {
		if (!ready("setLanguage") || loc == null)
			return LANG_NOT_SUPPORTED;
		int result = ATLVoices.availability(loc);
		if (result >= LANG_AVAILABLE)
			mVoice = ATLVoices.find(loc);
		return result;
	}

	/* AOSP TextToSpeech.isLanguageAvailable() */
	public int isLanguageAvailable(final java.util.Locale loc) {
		return ready("isLanguageAvailable") ? ATLVoices.availability(loc) : LANG_NOT_SUPPORTED;
	}

	/* AOSP TextToSpeech.isSpeaking() */
	public boolean isSpeaking() {
		return mSpeaker.isSpeaking();
	}

	/* the parameters of a call: Engine.KEY_PARAM_*, as numbers or strings, over the ones set for all */
	private ATLSpeaker.Item item(android.os.Bundle params, String utteranceId) {
		ATLSpeaker.Item item = new ATLSpeaker.Item();
		item.utteranceId = utteranceId;
		synchronized (mParams) {
			item.rate = mParams.getInt("rate", 100);
			item.pitch = mParams.getInt("pitch", 100);
			item.attributes = (android.media.AudioAttributes)mParams.getParcelable("audioAttributes");
		}
		if (params != null) {
			item.volume = Math.max(0, Math.min(1, number(params, Engine.KEY_PARAM_VOLUME, 1)));
			item.pan = Math.max(-1, Math.min(1, number(params, Engine.KEY_PARAM_PAN, 0)));
			int stream = (int)number(params, Engine.KEY_PARAM_STREAM, -1);
			if (stream >= 0)
				item.attributes = new android.media.AudioAttributes.Builder().setLegacyStreamType(stream).build();
		}
		if (item.attributes == null)
			item.attributes = new android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA)
			                      .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build();
		Voice voice = mVoice;
		item.voice = voice.getName();
		return item;
	}

	private static float number(android.os.Bundle params, String key, float otherwise) {
		Object value = params.get(key);
		try {
			return value instanceof Number ? ((Number)value).floatValue() : value != null ? Float.parseFloat(value.toString()) : otherwise;
		} catch (NumberFormatException e) {
			return otherwise;
		}
	}

	private static android.os.Bundle bundle(java.util.Map<String, String> params) {
		if (params == null)
			return null;
		android.os.Bundle bundle = new android.os.Bundle();
		for (java.util.Map.Entry<String, String> entry : params.entrySet())
			bundle.putString(entry.getKey(), entry.getValue());
		return bundle;
	}

	private static String utteranceId(java.util.Map<String, String> params) {
		return params == null ? null : params.get(Engine.KEY_PARAM_UTTERANCE_ID);
	}

	private int queue(ATLSpeaker.Item item, int queueMode) {
		if (queueMode != QUEUE_ADD)
			mSpeaker.stop();
		mSpeaker.add(item);
		return SUCCESS;
	}

	/* AOSP TextToSpeech.speak(CharSequence, int, Bundle, String) */
	public int speak(final CharSequence text, final int queueMode, final android.os.Bundle params, final String utteranceId) {
		if (!ready("speak") || text == null)
			return ERROR;
		ATLSpeaker.Item item = item(params, utteranceId);
		synchronized (mSounds) {
			item.sound = mSounds.get(text.toString());
		}
		if (item.sound == null)
			item.text = text.toString();
		return queue(item, queueMode);
	}

	/* AOSP TextToSpeech.speak(String, int, HashMap) */
	@Deprecated
	public int speak(final String text, final int queueMode, final java.util.HashMap<String, String> params) {
		return speak(text, queueMode, bundle(params), utteranceId(params));
	}

	/* AOSP TextToSpeech.addSpeech(): a sound for a text */
	public int addSpeech(String text, android.net.Uri uri) {
		synchronized (mSounds) {
			mSounds.put(text, uri);
		}
		return SUCCESS;
	}

	public int addSpeech(CharSequence text, String packagename, int resourceId) {
		return addSpeech(text.toString(), resourceUri(packagename, resourceId));
	}

	public int addSpeech(String text, String packagename, int resourceId) {
		return addSpeech(text, resourceUri(packagename, resourceId));
	}

	public int addSpeech(CharSequence text, java.io.File file) {
		return addSpeech(text.toString(), android.net.Uri.fromFile(file));
	}

	public int addSpeech(String text, String filename) {
		return addSpeech(text, android.net.Uri.parse(filename));
	}

	private static android.net.Uri resourceUri(String packagename, int resourceId) {
		return new android.net.Uri.Builder().scheme("android.resource").encodedAuthority(packagename).appendEncodedPath(String.valueOf(resourceId)).build();
	}

	/* AOSP TextToSpeech.setSpeechRate(): kept in the request parameters (Engine.KEY_PARAM_RATE), needs no engine */
	private final android.os.Bundle mParams = new android.os.Bundle();

	public int setSpeechRate(float speechRate) {
		if (speechRate > 0.0f) {
			int intRate = (int)(speechRate * 100);
			if (intRate > 0) {
				synchronized (mParams) {
					mParams.putInt("rate", intRate);
				}
				return SUCCESS;
			}
		}
		return ERROR;
	}

	public int stop() {
		mSpeaker.stop();
		return SUCCESS;
	}

	/* AOSP setPitch(): kept in the request parameters (Engine.KEY_PARAM_PITCH), needs no engine */
	public int setPitch(float pitch) {
		if (pitch > 0.0f) {
			int intPitch = (int)(pitch * 100);
			if (intPitch > 0) {
				synchronized (mParams) {
					mParams.putInt("pitch", intPitch);
				}
				return SUCCESS;
			}
		}
		return ERROR;
	}

	/* AOSP setAudioAttributes(): kept in the request parameters (Engine.KEY_PARAM_AUDIO_ATTRIBUTES) */
	public int setAudioAttributes(android.media.AudioAttributes audioAttributes) {
		if (audioAttributes != null) {
			synchronized (mParams) {
				mParams.putParcelable("audioAttributes", audioAttributes);
			}
			return SUCCESS;
		}
		return ERROR;
	}

	/* AOSP addEarcon(): the earcon map is kept locally, needs no engine */
	public int addEarcon(String earcon, String packagename, int resourceId) {
		return addEarcon(earcon, resourceUri(packagename, resourceId));
	}

	public int addEarcon(String earcon, String filename) {
		return addEarcon(earcon, android.net.Uri.parse(filename));
	}

	public int addEarcon(String earcon, java.io.File file) {
		return addEarcon(earcon, android.net.Uri.fromFile(file));
	}

	public int addEarcon(String earcon, android.net.Uri uri) {
		synchronized (mEarcons) {
			mEarcons.put(earcon, uri);
			return SUCCESS;
		}
	}

	public int playEarcon(final String earcon, final int queueMode, final android.os.Bundle params, final String utteranceId) {
		android.net.Uri sound;
		synchronized (mEarcons) {
			sound = mEarcons.get(earcon);
		}
		if (!ready("playEarcon") || sound == null)
			return ERROR;
		ATLSpeaker.Item item = item(params, utteranceId);
		item.sound = sound;
		return queue(item, queueMode);
	}

	@Deprecated
	public int playEarcon(final String earcon, final int queueMode, final java.util.HashMap<String, String> params) {
		return playEarcon(earcon, queueMode, bundle(params), utteranceId(params));
	}

	public int playSilentUtterance(final long durationInMs, final int queueMode, final String utteranceId) {
		if (!ready("playSilentUtterance"))
			return ERROR;
		ATLSpeaker.Item item = item(null, utteranceId);
		item.silence = durationInMs;
		return queue(item, queueMode);
	}

	@Deprecated
	public int playSilence(final long durationInMs, final int queueMode, final java.util.HashMap<String, String> params) {
		return playSilentUtterance(durationInMs, queueMode, utteranceId(params));
	}

	private int synthesizeToFile(CharSequence text, android.os.Bundle params, java.io.OutputStream file, String utteranceId) {
		ATLSpeaker.Item item = item(params, utteranceId);
		item.text = text.toString();
		item.file = file;
		return queue(item, QUEUE_ADD);
	}

	public int synthesizeToFile(final CharSequence text, final android.os.Bundle params, final java.io.File file, final String utteranceId) {
		if (!ready("synthesizeToFile"))
			return ERROR;
		try {
			return synthesizeToFile(text, params, new java.io.FileOutputStream(file), utteranceId);
		} catch (java.io.IOException e) {
			android.util.Log.e("TextToSpeech", "Can't use " + file, e);
			return ERROR;
		}
	}

	public int synthesizeToFile(final CharSequence text, final android.os.Bundle params, final android.os.ParcelFileDescriptor fileDescriptor, final String utteranceId) {
		if (!ready("synthesizeToFile"))
			return ERROR;
		try {
			return synthesizeToFile(text, params, new android.os.ParcelFileDescriptor.AutoCloseOutputStream(fileDescriptor.dup()), utteranceId);
		} catch (java.io.IOException e) {
			android.util.Log.e("TextToSpeech", "Can't use the file", e);
			return ERROR;
		}
	}

	@Deprecated
	public int synthesizeToFile(final String text, final java.util.HashMap<String, String> params, final String filename) {
		return synthesizeToFile(text, bundle(params), new java.io.File(filename), utteranceId(params));
	}

	public java.util.Set<java.util.Locale> getAvailableLanguages() {
		if (!ready("getAvailableLanguages"))
			return null;
		java.util.Set<java.util.Locale> languages = new java.util.HashSet<>();
		for (Voice voice : ATLVoices.all())
			languages.add(voice.getLocale());
		return languages;
	}

	public java.util.Set<Voice> getVoices() {
		return ready("getVoices") ? new java.util.LinkedHashSet<>(ATLVoices.all()) : null;
	}

	public int setVoice(final Voice voice) {
		if (!ready("setVoice") || voice == null)
			return ERROR;
		for (Voice known : ATLVoices.all()) {
			if (known.getName().equals(voice.getName())) {
				mVoice = known;
				return SUCCESS;
			}
		}
		return ERROR;
	}

	public Voice getVoice() {
		return ready("getVoice") ? mVoice : null;
	}

	@Deprecated
	public java.util.Locale getLanguage() {
		return ready("getLanguage") ? mVoice.getLocale() : null;
	}

	@Deprecated
	public java.util.Locale getDefaultLanguage() {
		return ready("getDefaultLanguage") ? getDefaultVoiceOfEngine().getLocale() : null;
	}

	@Deprecated
	public java.util.Set<String> getFeatures(final java.util.Locale locale) {
		return ready("getFeatures") && ATLVoices.availability(locale) >= LANG_AVAILABLE ? new java.util.HashSet<String>() : null;
	}

	/* AOSP: deprecated, the engine is chosen in the constructor */
	@Deprecated
	public int setEngineByPackageName(String enginePackageName) {
		return ATLVoices.ENGINE.equals(enginePackageName) ? SUCCESS : ERROR;
	}

	@Deprecated
	public boolean areDefaultsEnforced() {
		return false;
	}

	public String getCurrentEngine() {
		return mReady ? ATLVoices.ENGINE : null;
	}

	/* AOSP getMaxSpeechInputLength() */
	public static int getMaxSpeechInputLength() {
		return 4000;
	}

	/* AOSP TtsEngines.getEngines(): the installed services for Engine.INTENT_ACTION_TTS_SERVICE, here ATL's engine first */
	public java.util.List<EngineInfo> getEngines() {
		android.content.pm.PackageManager pm = mContext.getPackageManager();
		java.util.List<android.content.pm.ResolveInfo> resolveInfos = pm.queryIntentServices(
		    new android.content.Intent("android.intent.action.TTS_SERVICE"), android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
		java.util.List<EngineInfo> engines = new java.util.ArrayList<EngineInfo>();
		if (ATLVoices.program() != null) {
			EngineInfo own = new EngineInfo();
			own.name = ATLVoices.ENGINE;
			own.label = ATLVoices.ENGINE_LABEL;
			own.system = true;
			own.priority = Integer.MAX_VALUE;
			engines.add(own);
		}
		if (resolveInfos == null)
			return engines;
		for (android.content.pm.ResolveInfo resolveInfo : resolveInfos) {
			android.content.pm.ServiceInfo service = resolveInfo.serviceInfo;
			if (service == null)
				continue;
			EngineInfo engine = new EngineInfo();
			engine.name = service.packageName;
			CharSequence label = service.loadLabel(pm);
			engine.label = label == null ? engine.name : label.toString();
			engine.icon = service.getIconResource();
			engine.system = service.applicationInfo != null
			    && (service.applicationInfo.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0;
			engine.priority = engine.system ? Integer.MAX_VALUE : 0;
			engines.add(engine);
		}
		return engines;
	}

	/* AOSP TtsEngines.getDefaultEngine(): the TTS_DEFAULT_SYNTH setting (unset in ATL), else the highest
	 * ranked engine if it is a system engine */
	public String getDefaultEngine() {
		for (EngineInfo engine : getEngines()) {
			if (engine.system)
				return engine.name;
		}
		return null;
	}

	/* AOSP TextToSpeech.EngineInfo */
	public static class EngineInfo {
		public String name;
		public String label;
		public int icon;
		public boolean system;
		public int priority;

		@Override
		public String toString() {
			return "EngineInfo{name=" + name + "}";
		}
	}

	public static interface OnInitListener {
		abstract void onInit(int status);
	}

	public static interface OnUtteranceCompletedListener {
		public abstract void onUtteranceCompleted(String utteranceId);
	}

	public Voice getDefaultVoice() {
		return ready("getDefaultVoice") ? getDefaultVoiceOfEngine() : null;
	}

	/* AOSP TextToSpeech.Engine */
	public class Engine {
		public static final int DEFAULT_RATE = 100;
		public static final int DEFAULT_PITCH = 100;
		public static final float DEFAULT_VOLUME = 1.0f;
		public static final float DEFAULT_PAN = 0.0f;
		public static final int DEFAULT_STREAM = android.media.AudioManager.STREAM_MUSIC;
		public static final int USE_DEFAULTS = 0;
		@Deprecated
		public static final String DEFAULT_ENGINE = "com.svox.pico";
		public static final int CHECK_VOICE_DATA_PASS = 1;
		public static final int CHECK_VOICE_DATA_FAIL = 0;
		@Deprecated
		public static final int CHECK_VOICE_DATA_BAD_DATA = -1;
		@Deprecated
		public static final int CHECK_VOICE_DATA_MISSING_DATA = -2;
		@Deprecated
		public static final int CHECK_VOICE_DATA_MISSING_VOLUME = -3;
		public static final String INTENT_ACTION_TTS_SERVICE = "android.intent.action.TTS_SERVICE";
		public static final String SERVICE_META_DATA = "android.speech.tts";
		public static final String ACTION_INSTALL_TTS_DATA = "android.speech.tts.engine.INSTALL_TTS_DATA";
		public static final String ACTION_TTS_DATA_INSTALLED = "android.speech.tts.engine.TTS_DATA_INSTALLED";
		public static final String ACTION_CHECK_TTS_DATA = "android.speech.tts.engine.CHECK_TTS_DATA";
		public static final String ACTION_GET_SAMPLE_TEXT = "android.speech.tts.engine.GET_SAMPLE_TEXT";
		public static final String EXTRA_SAMPLE_TEXT = "sampleText";
		public static final String EXTRA_AVAILABLE_VOICES = "availableVoices";
		public static final String EXTRA_UNAVAILABLE_VOICES = "unavailableVoices";
		@Deprecated
		public static final String EXTRA_VOICE_DATA_ROOT_DIRECTORY = "dataRoot";
		@Deprecated
		public static final String EXTRA_VOICE_DATA_FILES = "dataFiles";
		@Deprecated
		public static final String EXTRA_VOICE_DATA_FILES_INFO = "dataFilesInfo";
		@Deprecated
		public static final String EXTRA_CHECK_VOICE_DATA_FOR = "checkVoiceDataFor";
		@Deprecated
		public static final String EXTRA_TTS_DATA_INSTALLED = "dataInstalled";
		public static final String KEY_PARAM_RATE = "rate";
		public static final String KEY_PARAM_VOICE_NAME = "voiceName";
		public static final String KEY_PARAM_LANGUAGE = "language";
		public static final String KEY_PARAM_COUNTRY = "country";
		public static final String KEY_PARAM_VARIANT = "variant";
		public static final String KEY_PARAM_ENGINE = "engine";
		public static final String KEY_PARAM_PITCH = "pitch";
		public static final String KEY_PARAM_STREAM = "streamType";
		public static final String KEY_PARAM_AUDIO_ATTRIBUTES = "audioAttributes";
		public static final String KEY_PARAM_UTTERANCE_ID = "utteranceId";
		public static final String KEY_PARAM_VOLUME = "volume";
		public static final String KEY_PARAM_PAN = "pan";
		public static final String KEY_PARAM_SESSION_ID = "sessionId";
		@Deprecated
		public static final String KEY_FEATURE_NETWORK_SYNTHESIS = "networkTts";
		@Deprecated
		public static final String KEY_FEATURE_EMBEDDED_SYNTHESIS = "embeddedTts";
		public static final String KEY_FEATURE_NETWORK_TIMEOUT_MS = "networkTimeoutMs";
		public static final String KEY_FEATURE_NETWORK_RETRIES_COUNT = "networkRetriesCount";
		public static final String KEY_FEATURE_NOT_INSTALLED = "notInstalled";
	}

	/* what the engine's activity for Engine.ACTION_CHECK_TTS_DATA answers: the languages as «eng-USA» */
	public static android.content.Intent atlCheckTtsData() {
		java.util.ArrayList<String> available = new java.util.ArrayList<>();
		for (Voice voice : ATLVoices.all()) {
			String country = ATLVoices.iso3Country(voice.getLocale());
			String name = ATLVoices.iso3Language(voice.getLocale()) + (country.isEmpty() ? "" : "-" + country);
			if (!available.contains(name))
				available.add(name);
		}
		return new android.content.Intent().putStringArrayListExtra(Engine.EXTRA_AVAILABLE_VOICES, available)
		           .putStringArrayListExtra(Engine.EXTRA_UNAVAILABLE_VOICES, new java.util.ArrayList<String>());
	}
}
