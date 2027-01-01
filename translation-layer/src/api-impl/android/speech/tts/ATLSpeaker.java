package android.speech.tts;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaPlayer;
import android.net.Uri;
import android.util.Log;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/* The queue of a TextToSpeech, which AOSP has in the engine's process (TextToSpeechService): one item after the other
 * on a thread that ends when it has had nothing to do for a while. */
class ATLSpeaker {
	private static final String TAG = "TextToSpeech";
	private static final int HEADER = 44; /* of a WAV file */
	private static final long IDLE_MS = 5000;

	/** One call of speak(), synthesizeToFile(), playEarcon() or playSilentUtterance(). */
	static class Item {
		String utteranceId;
		String text;
		String voice;
		int rate = 100; /* percent */
		int pitch = 100;
		float volume = 1, pan = 0;
		AudioAttributes attributes;
		OutputStream file; /* the sound goes there instead of the speaker */
		Uri sound; /* instead of a text */
		long silence; /* ms, instead of a text */
	}

	private final android.content.Context context;
	private final ArrayDeque<Item> queue = new ArrayDeque<>();
	private Thread thread;
	private Item current;
	private boolean stopped; /* current shall end */
	private Process process;
	private AudioTrack track; /* what is spoken now */
	private volatile UtteranceProgressListener listener;

	ATLSpeaker(android.content.Context context) {
		this.context = context;
	}

	void setListener(UtteranceProgressListener listener) {
		this.listener = listener;
	}

	synchronized void add(Item item) {
		queue.add(item);
		notifyAll();
		if (thread == null) {
			thread = new Thread(this::run, "TextToSpeech");
			thread.start();
		}
	}

	synchronized boolean isSpeaking() {
		return current != null || !queue.isEmpty();
	}

	/** TextToSpeechService.SynthHandler.stopForApp(): what waits and what is spoken ends, with onStop() */
	void stop() {
		List<Item> dropped;
		synchronized (this) {
			dropped = new ArrayList<>(queue);
			queue.clear();
			if (current != null) {
				stopped = true;
				if (process != null)
					process.destroy();
				if (track != null)
					track.pause(); // wakes a write() that waits
				notifyAll();
			}
		}
		for (Item item : dropped) {
			close(item);
			if (item.utteranceId != null && listener != null)
				listener.onStop(item.utteranceId, false);
		}
	}

	private synchronized boolean isStopped() {
		return stopped;
	}

	private void run() {
		while (true) {
			Item item;
			synchronized (this) {
				current = null;
				stopped = false;
				long end = System.currentTimeMillis() + IDLE_MS;
				while (queue.isEmpty()) {
					long left = end - System.currentTimeMillis();
					if (left <= 0) {
						thread = null;
						return;
					}
					try {
						wait(left);
					} catch (InterruptedException e) {
					}
				}
				item = current = queue.poll();
			}
			String id = item.utteranceId;
			int error = 0;
			try {
				if (item.text != null) {
					speak(item);
				} else {
					start(item);
					if (item.sound != null)
						play(item.sound);
					else
						pause(item.silence);
				}
			} catch (IOException | RuntimeException e) {
				Log.w(TAG, "speaking failed", e);
				error = TextToSpeech.ERROR_SYNTHESIS;
			}
			close(item);
			UtteranceProgressListener to = listener;
			if (id == null || to == null)
				continue;
			if (isStopped())
				to.onStop(id, true);
			else if (error != 0)
				to.onError(id, error);
			else
				to.onDone(id);
		}
	}

	private static void close(Item item) {
		if (item.file == null)
			return;
		try {
			item.file.close();
		} catch (IOException e) {
			Log.w(TAG, "closing the file failed", e);
		}
	}

	private void start(Item item) {
		if (item.utteranceId != null && listener != null)
			listener.onStart(item.utteranceId);
	}

	private synchronized void pause(long ms) {
		long end = System.currentTimeMillis() + ms, left;
		while (!stopped && (left = end - System.currentTimeMillis()) > 0) {
			try {
				wait(left);
			} catch (InterruptedException e) {
			}
		}
	}

	private void play(Uri sound) throws IOException {
		MediaPlayer player = new MediaPlayer();
		try {
			player.setDataSource(context, sound);
			player.prepare();
			player.start();
			pause(player.getDuration());
		} finally {
			player.release();
		}
	}

	private static int clamp(int value, int low, int high) {
		return Math.max(low, Math.min(high, value));
	}

	private void speak(Item item) throws IOException {
		/* espeak-ng: 175 words a minute and a pitch of 50 are its normal voice */
		Process p = ATLVoices.command("-v", item.voice, "-s", String.valueOf(clamp(175 * item.rate / 100, 80, 900)), "-p",
		                              String.valueOf(clamp(50 * item.pitch / 100, 0, 99)), "-b", "1", "--stdin", "--stdout").start();
		synchronized (this) {
			process = p;
			if (stopped)
				p.destroy();
		}
		try {
			p.getErrorStream().close();
			OutputStream text = p.getOutputStream();
			text.write(item.text.getBytes("UTF-8"));
			text.close();
			InputStream sound = p.getInputStream();
			byte[] header = new byte[HEADER];
			if (ATLVoices.readFully(sound, header) < HEADER) {
				start(item);
				if (!isStopped() && !item.text.trim().isEmpty())
					throw new IOException("no sound from espeak-ng");
				return;
			}
			int rate = (header[24] & 0xff) | (header[25] & 0xff) << 8 | (header[26] & 0xff) << 16;
			UtteranceProgressListener to = item.utteranceId != null ? listener : null;
			if (to != null)
				to.onBeginSynthesis(item.utteranceId, rate, AudioFormat.ENCODING_PCM_16BIT, 1);
			start(item);
			if (item.file != null) {
				writeFile(item, to, sound, header);
				return;
			}
			AudioTrack track = new AudioTrack(item.attributes, new AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
			                       .setChannelMask(item.pan == 0 ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO).build(),
			                       rate / 2, AudioTrack.MODE_STREAM, 0);
			synchronized (this) {
				this.track = track;
				if (!stopped)
					track.play();
			}
			long begin = System.currentTimeMillis();
			byte[] data = new byte[rate / 5 / 2 * 2]; // a tenth of a second, so that stop() is heard at once
			long frames = 0;
			int n;
			while (!isStopped() && (n = ATLVoices.readFully(sound, data) & ~1) > 0) {
				if (to != null)
					to.onAudioAvailable(item.utteranceId, java.util.Arrays.copyOf(data, n));
				byte[] louder = mix(data, n, item);
				track.write(louder, 0, item.pan == 0 ? n : 2 * n);
				frames += n / 2;
			}
			/* until the last of it was heard; some outputs never report that */
			long end = begin + frames * 1000 / rate + 500;
			while (!isStopped() && track.getPlaybackHeadPosition() < frames && System.currentTimeMillis() < end)
				pause(20);
			if (isStopped())
				track.flush();
		} finally {
			p.destroy();
			synchronized (this) {
				process = null;
				if (track != null)
					track.release();
				track = null;
			}
		}
	}

	/** the volume and the side (Engine.KEY_PARAM_VOLUME, KEY_PARAM_PAN) */
	private static byte[] mix(byte[] data, int length, Item item) {
		if (item.volume == 1 && item.pan == 0)
			return data;
		int channels = item.pan == 0 ? 1 : 2;
		byte[] out = new byte[length * channels];
		for (int i = 0; i < length; i += 2) {
			int sample = (short)((data[i] & 0xff) | data[i + 1] << 8);
			for (int c = 0; c < channels; c++) {
				float side = c == 0 ? Math.min(1, 1 - item.pan) : Math.min(1, 1 + item.pan);
				int value = Math.round(sample * item.volume * side);
				out[i * channels + 2 * c] = (byte)value;
				out[i * channels + 2 * c + 1] = (byte)(value >> 8);
			}
		}
		return out;
	}

	private void writeFile(Item item, UtteranceProgressListener to, InputStream sound, byte[] header) throws IOException {
		java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream();
		byte[] data = new byte[8192];
		int n;
		while ((n = sound.read(data)) > 0) {
			all.write(data, 0, n);
			if (to != null)
				to.onAudioAvailable(item.utteranceId, java.util.Arrays.copyOf(data, n));
		}
		if (isStopped())
			return;
		/* the program does not know the length when it writes the header */
		for (int i = 0; i < 4; i++) {
			header[4 + i] = (byte)((all.size() + HEADER - 8) >> 8 * i);
			header[40 + i] = (byte)(all.size() >> 8 * i);
		}
		item.file.write(header);
		all.writeTo(item.file);
		item.file.flush();
	}
}
