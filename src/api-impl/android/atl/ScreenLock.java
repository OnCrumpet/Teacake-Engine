package android.atl;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.DialogInterface;
import android.os.SystemClock;
import android.text.InputType;
import android.text.TextUtils;
import android.util.Base64;
import android.util.Slog;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.function.Consumer;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * The device credential of BiometricPrompt and KeyguardManager. On Android it is the PIN or password of the lock
 * screen (LockSettingsService). The desktop's own password cannot be checked from here, so the user chooses one for
 * all Android apps, the first time an app asks for it. Like the rest of the apps' data it is kept in the user's files,
 * as a salted hash: it keeps others at the computer out of an app, not out of its files.
 */
public final class ScreenLock {
	private static final String TAG = "ScreenLock";
	private static final int ITERATIONS = 120000;
	private static final int MIN_LENGTH = 4; // LockPatternUtils.MIN_LOCK_PASSWORD_SIZE
	/* LockSettingsService: after five wrong ones in a row the next try has to wait 30 seconds */
	private static final int TRIES = 5;
	private static final long TIMEOUT = 30000;

	private static int wrong;
	private static long blockedUntil;

	private ScreenLock() {}

	private static File file() {
		String data = System.getenv("XDG_DATA_HOME");
		if (data == null || data.isEmpty())
			data = System.getenv("HOME") + "/.local/share";
		return new File(data, "android_screen_lock");
	}

	public static boolean isSet() {
		return file().exists();
	}

	private static byte[] hash(String credential, byte[] salt, int iterations) throws GeneralSecurityException {
		return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(new PBEKeySpec(credential.toCharArray(), salt, iterations, 160)).getEncoded();
	}

	private static void set(String credential) throws GeneralSecurityException, IOException {
		byte[] salt = new byte[16];
		new SecureRandom().nextBytes(salt);
		String line = ITERATIONS + " " + Base64.encodeToString(salt, Base64.NO_WRAP) + " " + Base64.encodeToString(hash(credential, salt, ITERATIONS), Base64.NO_WRAP) + "\n";
		File file = file();
		File part = File.createTempFile("android_screen_lock", null, file.getParentFile());
		Files.setPosixFilePermissions(part.toPath(), PosixFilePermissions.fromString("rw-------"));
		Files.write(part.toPath(), line.getBytes(StandardCharsets.UTF_8));
		Files.move(part.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE);
	}

	private static boolean matches(String credential) throws GeneralSecurityException, IOException {
		String[] parts = new String(Files.readAllBytes(file().toPath()), StandardCharsets.UTF_8).trim().split(" ");
		byte[] hash = hash(credential, Base64.decode(parts[1], 0), Integer.parseInt(parts[0]));
		return MessageDigest.isEqual(hash, Base64.decode(parts[2], 0));
	}

	/* SystemUI's prompt lies over whatever is shown, also when the app asks with its application context: such a
	 * dialog would be a desktop window of its own beside the app's */
	private static Context window(Context app) {
		for (Context c = app; c instanceof ContextWrapper; c = ((ContextWrapper)c).getBaseContext()) {
			if (c instanceof Activity)
				return app;
		}
		final Activity current = Activity.nativeCurrentActivity();
		return current != null && !current.isFinishing() ? current : app;
	}

	/**
	 * Asks for the PIN, or lets the user choose it when there is none yet. The answer comes on the main thread: true
	 * when it was right, false when the user cancelled. The returned dialog can be dismissed, then no answer comes.
	 */
	public static AlertDialog confirm(Context app, CharSequence title, final CharSequence description, final Consumer<Boolean> answer) {
		final boolean choose = !isSet();
		/* SystemUI's look, not the app's: its theme may have no styles for the fields at all */
		final Context context = new ContextThemeWrapper(window(app), com.android.internal.R.style.Theme_Material_Light_Dialog_Alert);
		final LinearLayout layout = new LinearLayout(context);
		layout.setOrientation(LinearLayout.VERTICAL);
		int padding = (int)(24 * context.getResources().getDisplayMetrics().density);
		layout.setPadding(padding, padding / 2, padding, 0);
		final TextView message = new TextView(context);
		message.setMinLines(TextUtils.isEmpty(description) ? 2 : 4); // the fields stay in place when the text changes
		message.setText(text(description, choose ? "Choose a PIN or password for your Android apps. Apps that lock themselves will ask for it. It cannot be recovered."
		                                         : "Enter the PIN or password of your Android apps."));
		layout.addView(message);
		final EditText first = field(context, layout, choose ? "New PIN or password" : "PIN or password");
		final EditText second = choose ? field(context, layout, "Repeat it") : null;

		final AlertDialog dialog = new AlertDialog.Builder(context)
		    .setTitle(TextUtils.isEmpty(title) ? "Confirm that it is you" : title)
		    .setView(layout)
		    .setPositiveButton(android.R.string.ok, null)
		    .setNegativeButton(android.R.string.cancel, new DialogInterface.OnClickListener() {
			    @Override
			    public void onClick(DialogInterface dialog, int which) {
				    answer.accept(false);
			    }
		    })
		    .setOnCancelListener(new DialogInterface.OnCancelListener() {
			    @Override
			    public void onCancel(DialogInterface dialog) {
				    answer.accept(false);
			    }
		    })
		    .create();
		dialog.setCanceledOnTouchOutside(false);
		dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
		dialog.show();
		final Runnable check = new Runnable() {
			@Override
			public void run() {
				String problem = choose ? choose(first.getText().toString(), second.getText().toString()) : check(first.getText().toString());
				if (problem == null) {
					dialog.dismiss();
					answer.accept(true);
					return;
				}
				message.setText(text(description, problem));
				first.setText("");
				if (choose)
					second.setText("");
				first.post(new Runnable() { // after the key that is being handled
					@Override
					public void run() {
						first.requestFocus();
					}
				});
			}
		};
		/* not the listener of setPositiveButton(): that closes the dialog, also after a wrong PIN */
		dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener() {
			@Override
			public void onClick(View v) {
				check.run();
			}
		});
		(choose ? second : first).setOnEditorActionListener(new TextView.OnEditorActionListener() {
			@Override
			public boolean onEditorAction(TextView v, int actionId, android.view.KeyEvent event) {
				if (event == null || event.getAction() == android.view.KeyEvent.ACTION_DOWN) // Enter comes down and up
					check.run();
				return true;
			}
		});
		first.requestFocus();
		return dialog;
	}

	private static String text(CharSequence description, String status) {
		return TextUtils.isEmpty(description) ? status : description + "\n\n" + status;
	}

	private static EditText field(Context context, LinearLayout layout, String hint) {
		EditText field = new EditText(context);
		field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
		field.setHint(hint);
		LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
		params.topMargin = Math.round(8 * context.getResources().getDisplayMetrics().density);
		layout.addView(field, params);
		return field;
	}

	/* null when it is set, else what is wrong */
	private static String choose(String first, String second) {
		if (first.length() < MIN_LENGTH)
			return "Use at least " + MIN_LENGTH + " characters.";
		if (!first.equals(second))
			return "The two are not the same. Try again.";
		try {
			set(first);
			return null;
		} catch (GeneralSecurityException | IOException e) {
			Slog.e(TAG, "cannot save the PIN", e);
			return "It could not be saved: " + e.getMessage();
		}
	}

	private static String check(String credential) {
		long wait = blockedUntil - SystemClock.elapsedRealtime();
		if (wait > 0)
			return "Too many wrong tries. Try again in " + (wait / 1000 + 1) + " seconds.";
		try {
			if (matches(credential)) {
				wrong = 0;
				return null;
			}
		} catch (GeneralSecurityException | IOException | RuntimeException e) {
			Slog.e(TAG, "cannot check the PIN", e);
			return "It could not be checked: " + e.getMessage();
		}
		if (++wrong % TRIES == 0)
			blockedUntil = SystemClock.elapsedRealtime() + TIMEOUT;
		return "That is not right. Try again.";
	}
}
