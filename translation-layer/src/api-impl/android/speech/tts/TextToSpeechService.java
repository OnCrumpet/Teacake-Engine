package android.speech.tts;

import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.MissingResourceException;
import java.util.Set;

/**
 * AOSP frameworks/base core/java/android/speech/tts/TextToSpeechService.java: the base of an app's speech engine. ATL's
 * TextToSpeech speaks with the engine of the computer and apps do not see each other, so nothing binds to such a
 * service; the class lets the app that brings one run (SmartVoice).
 */
public abstract class TextToSpeechService extends Service {
	@Override
	public void onCreate() {
		super.onCreate();
		/* AOSP: the default language is loaded at the start */
		Locale locale = Locale.getDefault();
		onLoadLanguage(iso3Language(locale), iso3Country(locale), locale.getVariant());
	}

	private static String iso3Language(Locale locale) {
		try {
			return locale.getISO3Language();
		} catch (MissingResourceException e) {
			return "";
		}
	}

	private static String iso3Country(Locale locale) {
		try {
			return locale.getISO3Country();
		} catch (MissingResourceException e) {
			return "";
		}
	}

	protected abstract int onIsLanguageAvailable(String lang, String country, String variant);

	protected abstract String[] onGetLanguage();

	protected abstract int onLoadLanguage(String lang, String country, String variant);

	protected abstract void onStop();

	protected abstract void onSynthesizeText(SynthesisRequest request, SynthesisCallback callback);

	protected Set<String> onGetFeaturesForLanguage(String lang, String country, String variant) {
		return new HashSet<String>();
	}

	private int getExpectedLanguageAvailableStatus(Locale locale) {
		if (!locale.getVariant().isEmpty())
			return TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE;
		return locale.getCountry().isEmpty() ? TextToSpeech.LANG_AVAILABLE : TextToSpeech.LANG_COUNTRY_AVAILABLE;
	}

	public List<Voice> onGetVoices() {
		// AOSP: a voice for each locale the engine supports completely
		List<Voice> voices = new ArrayList<Voice>();
		for (Locale locale : Locale.getAvailableLocales()) {
			try {
				if (onIsLanguageAvailable(locale.getISO3Language(), locale.getISO3Country(), locale.getVariant()) != getExpectedLanguageAvailableStatus(locale))
					continue;
			} catch (MissingResourceException e) {
				continue; // no three letter code, so the engine cannot support it
			}
			Set<String> features = onGetFeaturesForLanguage(locale.getISO3Language(), locale.getISO3Country(), locale.getVariant());
			String name = onGetDefaultVoiceNameFor(locale.getISO3Language(), locale.getISO3Country(), locale.getVariant());
			voices.add(new Voice(name, locale, Voice.QUALITY_NORMAL, Voice.LATENCY_NORMAL, false, features));
		}
		return voices;
	}

	public String onGetDefaultVoiceNameFor(String lang, String country, String variant) {
		Locale locale;
		switch (onIsLanguageAvailable(lang, country, variant)) {
			case TextToSpeech.LANG_AVAILABLE:
				locale = new Locale(lang);
				break;
			case TextToSpeech.LANG_COUNTRY_AVAILABLE:
				locale = new Locale(lang, country);
				break;
			case TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE:
				locale = new Locale(lang, country, variant);
				break;
			default:
				return null;
		}
		String name = TextToSpeechService.toLanguageTag(locale);
		return onIsValidVoiceName(name) == TextToSpeech.SUCCESS ? name : null;
	}

	/* AOSP: TtsEngines.normalizeTTSLocale(locale).toLanguageTag(), which turns three letter codes to two letter ones */
	private static String toLanguageTag(Locale locale) {
		String language = locale.getLanguage();
		String country = locale.getCountry();
		for (String two : Locale.getISOLanguages()) {
			if (iso3Language(new Locale(two)).equals(language))
				language = two;
		}
		for (String two : Locale.getISOCountries()) {
			if (iso3Country(new Locale("", two)).equals(country))
				country = two;
		}
		return new Locale(language, country, locale.getVariant()).toLanguageTag();
	}

	public int onLoadVoice(String voiceName) {
		Locale locale = Locale.forLanguageTag(voiceName);
		try {
			int available = onIsLanguageAvailable(locale.getISO3Language(), locale.getISO3Country(), locale.getVariant());
			if (available != getExpectedLanguageAvailableStatus(locale))
				return TextToSpeech.ERROR;
			onLoadLanguage(locale.getISO3Language(), locale.getISO3Country(), locale.getVariant());
			return TextToSpeech.SUCCESS;
		} catch (MissingResourceException e) {
			return TextToSpeech.ERROR;
		}
	}

	public int onIsValidVoiceName(String voiceName) {
		Locale locale = Locale.forLanguageTag(voiceName);
		if (locale == null)
			return TextToSpeech.ERROR;
		try {
			int available = onIsLanguageAvailable(locale.getISO3Language(), locale.getISO3Country(), locale.getVariant());
			return available == getExpectedLanguageAvailableStatus(locale) ? TextToSpeech.SUCCESS : TextToSpeech.ERROR;
		} catch (MissingResourceException e) {
			return TextToSpeech.ERROR;
		}
	}

	@Override
	public IBinder onBind(Intent intent) {
		return null;
	}
}
