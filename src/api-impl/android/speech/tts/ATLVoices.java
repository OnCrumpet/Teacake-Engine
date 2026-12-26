package android.speech.tts;

import android.util.Log;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.MissingResourceException;

/* The voices of ATL's speech engine: the program espeak-ng, which comes along and works without the internet. It is
 * started for each text and ends with it, so an app that does not speak pays nothing for it. */
class ATLVoices {
	private static final String TAG = "TextToSpeech";
	static final String ENGINE = "org.espeak.ng";
	static final String ENGINE_LABEL = "eSpeak NG";

	private static List<Voice> voices;

	/** The program, null if it is not installed. */
	static File program() {
		String path = System.getenv("PATH");
		for (String dir : ((path != null ? path + ":" : "") + "/app/bin:/usr/bin").split(":")) {
			File file = new File(dir, "espeak-ng");
			if (file.canExecute())
				return file;
		}
		return null;
	}

	static ProcessBuilder command(String... arguments) {
		File program = program();
		List<String> command = new ArrayList<>();
		command.add(program.getPath());
		File data = new File(program.getParentFile().getParentFile(), "share/espeak-ng-data");
		if (data.isDirectory())
			command.add("--path=" + data.getParent());
		Collections.addAll(command, arguments);
		return new ProcessBuilder(command);
	}

	/** All voices, the preferred one of a language first; empty without the program. */
	static synchronized List<Voice> all() {
		if (voices != null)
			return voices;
		List<Voice> found = new ArrayList<>();
		if (program() != null) {
			try {
				Process process = command("--voices").start();
				process.getOutputStream().close();
				process.getErrorStream().close();
				BufferedReader reader = new BufferedReader(new InputStreamReader(process.getInputStream(), "UTF-8"));
				reader.readLine(); // the names of the columns: Pty Language Age/Gender VoiceName File Other Languages
				String line;
				while ((line = reader.readLine()) != null) {
					String[] columns = line.trim().split("\\s+");
					if (columns.length < 5)
						continue;
					Locale locale = localeOf(columns[1]);
					if (locale != null)
						found.add(new Voice(columns[1], locale, Voice.QUALITY_NORMAL, Voice.LATENCY_LOW, false, Collections.<String>emptySet()));
				}
				process.waitFor();
			} catch (IOException | InterruptedException e) {
				Log.w(TAG, "no voices", e);
			}
		}
		voices = found;
		return voices;
	}

	/** The locale of a language of espeak-ng («en-gb-scotland», «cmn»), null for one that Java has no name for. */
	private static Locale localeOf(String language) {
		switch (language) {
			case "cmn":
				return Locale.SIMPLIFIED_CHINESE;
			case "yue":
				return new Locale("yue", "HK");
		}
		Locale locale = Locale.forLanguageTag(language);
		return locale.getLanguage().isEmpty() ? null : locale;
	}

	/** Two languages are the same in any spelling («en» and «eng», «he» and «iw»). */
	private static boolean sameLanguage(Locale a, Locale b) {
		return a.getLanguage().equals(b.getLanguage()) || iso3Language(a).equals(iso3Language(b));
	}

	static String iso3Language(Locale locale) {
		try {
			String language = locale.getISO3Language();
			return "nob".equals(language) ? "nor" : language;
		} catch (MissingResourceException e) {
			return locale.getLanguage();
		}
	}

	static String iso3Country(Locale locale) {
		try {
			return locale.getISO3Country();
		} catch (MissingResourceException e) {
			return locale.getCountry();
		}
	}

	/** The best voice for a locale, null if its language is not spoken: the one of its country, else that of the
	 * language alone, else American English and the first one of other languages. */
	static Voice find(Locale locale) {
		Voice best = null;
		int bestScore = 0;
		for (Voice voice : all()) {
			Locale of = voice.getLocale();
			if (!sameLanguage(of, locale))
				continue;
			boolean plain = of.getVariant().isEmpty() && of.getScript().isEmpty() && of.getExtensionKeys().isEmpty();
			int score = 1 + (plain ? 1 : 0);
			if (!locale.getCountry().isEmpty() && iso3Country(of).equals(iso3Country(locale)))
				score += 8;
			else if ("419".equals(of.getCountry()) && !locale.getCountry().isEmpty() && !"ES".equals(locale.getCountry()))
				score += 5; // Latin America
			else if (of.getCountry().isEmpty() && of.getScript().isEmpty())
				score += 4;
			else if ("US".equals(of.getCountry()))
				score += 2;
			if (score > bestScore) {
				best = voice;
				bestScore = score;
			}
		}
		return best;
	}

	/** TextToSpeech.isLanguageAvailable() */
	static int availability(Locale locale) {
		Voice voice = locale == null ? null : find(locale);
		if (voice == null)
			return TextToSpeech.LANG_NOT_SUPPORTED;
		if (!locale.getCountry().isEmpty() && iso3Country(voice.getLocale()).equals(iso3Country(locale)))
			return TextToSpeech.LANG_COUNTRY_AVAILABLE;
		return TextToSpeech.LANG_AVAILABLE;
	}

	/** reads until the array is full or the stream ends; the bytes read */
	static int readFully(InputStream in, byte[] data) throws IOException {
		int length = 0, n;
		while (length < data.length && (n = in.read(data, length, data.length - length)) > 0)
			length += n;
		return length;
	}
}
