package android.speech.tts;

import android.os.Bundle;

/** AOSP frameworks/base core/java/android/speech/tts/SynthesisRequest.java: what a speech engine is asked to say */
public final class SynthesisRequest {
	private final CharSequence mText;
	private final Bundle mParams;
	private String mVoiceName;
	private String mLanguage;
	private String mCountry;
	private String mVariant;
	private int mSpeechRate = 100; // TextToSpeech.Engine.DEFAULT_RATE and DEFAULT_PITCH
	private int mPitch = 100;
	private int mCallerUid;

	public SynthesisRequest(String text, Bundle params) {
		this((CharSequence)text, params);
	}

	public SynthesisRequest(CharSequence text, Bundle params) {
		mText = text;
		mParams = new Bundle(params); // AOSP: a copy, the request is unmodifiable
	}

	@Deprecated
	public String getText() {
		return mText.toString();
	}

	public CharSequence getCharSequenceText() {
		return mText;
	}

	public String getVoiceName() {
		return mVoiceName;
	}

	public String getLanguage() {
		return mLanguage;
	}

	public String getCountry() {
		return mCountry;
	}

	public String getVariant() {
		return mVariant;
	}

	public int getSpeechRate() {
		return mSpeechRate;
	}

	public int getPitch() {
		return mPitch;
	}

	public Bundle getParams() {
		return mParams;
	}

	public int getCallerUid() {
		return mCallerUid;
	}
}
