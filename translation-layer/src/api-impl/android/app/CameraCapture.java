package android.app;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.GradientDrawable;
import android.hardware.Camera;
import android.media.CamcorderProfile;
import android.media.MediaRecorder;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Slog;
import android.view.Gravity;
import android.view.TextureView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.util.List;

/* MediaStore.ACTION_IMAGE_CAPTURE and ACTION_VIDEO_CAPTURE, which the camera app answers on Android: a dialog with the
 * camera's picture and a button, then the picture or video to keep or to take again. The desktop asks the user
 * before the camera is used. */
class CameraCapture implements TextureView.SurfaceTextureListener {
	private static final String TAG = "CameraCapture";
	/* Camera2's CaptureModule.onCaptureDone(): the small picture for an app that names no file */
	private static final int THUMBNAIL_PIXELS = 50 * 1024;

	interface Listener {
		void onCaptured(int resultCode, Intent data);
	}

	private final Activity activity;
	private final Listener listener;
	private final boolean video;
	private final Uri output;
	private final int durationLimit;
	private final Dialog dialog;
	private final FrameLayout frame;
	private final TextureView preview;
	private final ImageView taken;
	private final TextView shutter, again, keep;
	private Camera camera;
	private MediaRecorder recorder;
	private boolean recording;
	private byte[] jpeg;
	private File videoFile;
	private Intent result;

	static boolean handles(Intent intent) {
		return MediaStore.ACTION_IMAGE_CAPTURE.equals(intent.getAction()) || MediaStore.ACTION_IMAGE_CAPTURE_SECURE.equals(intent.getAction())
		    || MediaStore.ACTION_VIDEO_CAPTURE.equals(intent.getAction());
	}

	CameraCapture(Activity activity, Intent intent, Listener listener) {
		this.activity = activity;
		this.listener = listener;
		video = MediaStore.ACTION_VIDEO_CAPTURE.equals(intent.getAction());
		output = (Uri)intent.getParcelableExtra(MediaStore.EXTRA_OUTPUT);
		durationLimit = intent.getIntExtra(MediaStore.EXTRA_DURATION_LIMIT, 0);

		frame = new FrameLayout(activity);
		frame.setBackgroundColor(Color.BLACK);
		preview = new TextureView(activity);
		preview.setSurfaceTextureListener(this);
		frame.addView(preview, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
		taken = new ImageView(activity);
		taken.setScaleType(ImageView.ScaleType.FIT_CENTER);
		taken.setBackgroundColor(Color.BLACK);
		taken.setVisibility(View.GONE);
		frame.addView(taken, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

		LinearLayout buttons = new LinearLayout(activity);
		buttons.setGravity(Gravity.CENTER);
		button(buttons, "\u2715", activity.getString(android.R.string.cancel), 48, 0x66000000, v -> cancel());
		again = button(buttons, "\u21ba", "Again", 48, 0x66000000, v -> again());
		shutter = button(buttons, "", video ? "Record" : "Take picture", 72, video ? 0xffd32f2f : Color.WHITE, v -> shoot());
		keep = button(buttons, "\u2713", activity.getString(android.R.string.ok), 72, 0xff2e7d32, v -> keep());
		frame.addView(buttons, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
		showTaken(false);

		dialog = new Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
		dialog.setContentView(frame);
		dialog.setOnDismissListener(d -> {
			release();
			if (result != null)
				listener.onCaptured(Activity.RESULT_OK, result);
			else
				listener.onCaptured(Activity.RESULT_CANCELED, new Intent());
		});
	}

	private TextView button(LinearLayout buttons, String sign, String description, int size, int color, View.OnClickListener click) {
		float density = activity.getResources().getDisplayMetrics().density;
		GradientDrawable circle = new GradientDrawable();
		circle.setShape(GradientDrawable.OVAL);
		circle.setColor(color);
		circle.setStroke(Math.round(2 * density), Color.WHITE);
		TextView button = new TextView(activity);
		button.setText(sign);
		button.setTextColor(Color.WHITE);
		button.setTextSize(22);
		button.setGravity(Gravity.CENTER);
		button.setBackground(circle);
		button.setContentDescription(description);
		button.setOnClickListener(click);
		LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(Math.round(size * density), Math.round(size * density));
		int margin = Math.round(16 * density);
		params.setMargins(margin, margin, margin, margin);
		buttons.addView(button, params);
		return button;
	}

	void show() {
		dialog.show();
	}

	private void showTaken(boolean show) {
		shutter.setVisibility(show ? View.GONE : View.VISIBLE);
		again.setVisibility(show ? View.VISIBLE : View.GONE);
		keep.setVisibility(show ? View.VISIBLE : View.GONE);
		if (!show)
			taken.setVisibility(View.GONE);
	}

	@Override
	public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
		try {
			camera = Camera.open();
			if (camera == null)
				camera = Camera.open(0);
			Camera.Parameters parameters = camera.getParameters();
			Camera.Size size = largest(parameters.getSupportedPreviewSizes(), 1280);
			parameters.setPreviewSize(size.width, size.height);
			Camera.Size picture = largest(parameters.getSupportedPictureSizes(), Integer.MAX_VALUE);
			parameters.setPictureSize(picture.width, picture.height);
			camera.setParameters(parameters);
			camera.setPreviewTexture(surface);
			camera.startPreview();
			fit(size.width, size.height);
		} catch (IOException | RuntimeException e) {
			/* no camera, or the user said no */
			Slog.w(TAG, "no camera: " + e);
			cancel();
		}
	}

	private static Camera.Size largest(List<Camera.Size> sizes, int maxWidth) {
		Camera.Size best = null;
		for (Camera.Size size : sizes)
			if (best == null || (size.width <= maxWidth && (best.width > maxWidth || size.width * size.height > best.width * best.height)))
				best = size;
		return best;
	}

	/* the whole picture in the middle of the window */
	private void fit(int width, int height) {
		float scale = Math.min(frame.getWidth() / (float)width, frame.getHeight() / (float)height);
		ViewGroup.LayoutParams params = preview.getLayoutParams();
		params.width = Math.round(width * scale);
		params.height = Math.round(height * scale);
		preview.setLayoutParams(params);
	}

	@Override
	public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {}

	@Override
	public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
		release();
		return true;
	}

	@Override
	public void onSurfaceTextureUpdated(SurfaceTexture surface) {}

	private void shoot() {
		if (camera == null)
			return;
		if (!video) {
			camera.takePicture(null, null, (data, c) -> {
				jpeg = data;
				taken.setImageBitmap(BitmapFactory.decodeByteArray(data, 0, data.length));
				taken.setVisibility(View.VISIBLE);
				showTaken(true);
			});
		} else if (recording) {
			stopRecording();
			showTaken(true);
		} else {
			record();
		}
	}

	private void record() {
		File dir = activity.getExternalFilesDir(Environment.DIRECTORY_MOVIES);
		videoFile = new File(dir, "VID_" + System.currentTimeMillis() + ".mp4");
		recorder = new MediaRecorder();
		try {
			boolean sound = activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
			CamcorderProfile profile = CamcorderProfile.get(0, CamcorderProfile.QUALITY_HIGH);
			camera.unlock();
			recorder.setCamera(camera);
			if (sound)
				recorder.setAudioSource(MediaRecorder.AudioSource.CAMCORDER);
			recorder.setVideoSource(MediaRecorder.VideoSource.CAMERA);
			recorder.setOutputFormat(profile.fileFormat);
			recorder.setVideoFrameRate(profile.videoFrameRate);
			recorder.setVideoSize(profile.videoFrameWidth, profile.videoFrameHeight);
			recorder.setVideoEncodingBitRate(profile.videoBitRate);
			recorder.setVideoEncoder(profile.videoCodec);
			if (sound)
				recorder.setAudioEncoder(profile.audioCodec);
			recorder.setOutputFile(videoFile);
			if (durationLimit > 0)
				recorder.setMaxDuration(durationLimit * 1000);
			recorder.setOnInfoListener((r, what, extra) -> {
				if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED && recording) {
					stopRecording();
					showTaken(true);
				}
			});
			recorder.prepare();
			recorder.start();
			recording = true;
			shutter.setText("\u25a0");
		} catch (IOException | RuntimeException e) {
			Slog.w(TAG, "cannot record: " + e);
			cancel();
		}
	}

	private void stopRecording() {
		recording = false;
		shutter.setText("");
		try {
			recorder.stop();
		} catch (RuntimeException e) {
			Slog.w(TAG, "nothing recorded: " + e);
		}
		recorder.release();
		recorder = null;
		if (camera != null)
			camera.lock();
	}

	private void again() {
		jpeg = null;
		if (videoFile != null)
			videoFile.delete();
		showTaken(false);
		if (camera != null)
			camera.startPreview();
	}

	private void keep() {
		try {
			if (video) {
				Uri uri = output;
				if (uri == null) {
					uri = android.content.ContentResolver.atlUriForFile(videoFile.getPath());
				} else {
					try (OutputStream out = activity.getContentResolver().openOutputStream(uri)) {
						java.nio.file.Files.copy(videoFile.toPath(), out);
					}
					videoFile.delete();
				}
				result = new Intent().setData(uri);
			} else if (output != null) {
				try (OutputStream out = activity.getContentResolver().openOutputStream(output)) {
					out.write(jpeg);
				}
				result = new Intent();
			} else {
				Bitmap picture = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
				double scale = Math.min(1, Math.sqrt(THUMBNAIL_PIXELS / (double)(picture.getWidth() * picture.getHeight())));
				Bitmap small = Bitmap.createScaledBitmap(picture, Math.max(1, (int)(picture.getWidth() * scale)), Math.max(1, (int)(picture.getHeight() * scale)), true);
				result = new Intent("inline-data").putExtra("data", small);
			}
		} catch (IOException | RuntimeException e) {
			Slog.w(TAG, "cannot save: " + e);
		}
		dialog.dismiss();
	}

	private void cancel() {
		if (video && videoFile != null)
			videoFile.delete();
		dialog.dismiss();
	}

	private void release() {
		if (recording)
			stopRecording();
		if (camera != null)
			camera.release();
		camera = null;
	}
}
