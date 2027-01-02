package android.telecom;

import android.os.OutcomeReceiver;
import java.util.Objects;
import java.util.concurrent.Executor;

/* AOSP telecomm/framework/java/android/telecom/TelecomManager.java: ATL has no telecom service, the answers are
 * those of the branch where getTelecomService() returns null */
public class TelecomManager {
	// constants of API 36 that native code and reflection look up by name
	public static final String ACTION_CHANGE_DEFAULT_DIALER = "android.telecom.action.CHANGE_DEFAULT_DIALER";
	public static final String ACTION_CHANGE_PHONE_ACCOUNTS = "android.telecom.action.CHANGE_PHONE_ACCOUNTS";
	public static final String ACTION_CONFIGURE_PHONE_ACCOUNT = "android.telecom.action.CONFIGURE_PHONE_ACCOUNT";
	public static final String ACTION_DEFAULT_CALL_SCREENING_APP_CHANGED = "android.telecom.action.DEFAULT_CALL_SCREENING_APP_CHANGED";
	public static final String ACTION_DEFAULT_DIALER_CHANGED = "android.telecom.action.DEFAULT_DIALER_CHANGED";
	public static final String ACTION_INCOMING_CALL = "android.telecom.action.INCOMING_CALL";
	public static final String ACTION_PHONE_ACCOUNT_REGISTERED = "android.telecom.action.PHONE_ACCOUNT_REGISTERED";
	public static final String ACTION_PHONE_ACCOUNT_UNREGISTERED = "android.telecom.action.PHONE_ACCOUNT_UNREGISTERED";
	public static final String ACTION_POST_CALL = "android.telecom.action.POST_CALL";
	public static final String ACTION_SHOW_CALL_ACCESSIBILITY_SETTINGS = "android.telecom.action.SHOW_CALL_ACCESSIBILITY_SETTINGS";
	public static final String ACTION_SHOW_CALL_SETTINGS = "android.telecom.action.SHOW_CALL_SETTINGS";
	public static final String ACTION_SHOW_MISSED_CALLS_NOTIFICATION = "android.telecom.action.SHOW_MISSED_CALLS_NOTIFICATION";
	public static final String ACTION_SHOW_RESPOND_VIA_SMS_SETTINGS = "android.telecom.action.SHOW_RESPOND_VIA_SMS_SETTINGS";
	public static final char DTMF_CHARACTER_PAUSE = '\u002c';
	public static final char DTMF_CHARACTER_WAIT = '\u003b';
	public static final int DURATION_LONG = 3;
	public static final int DURATION_MEDIUM = 2;
	public static final int DURATION_SHORT = 1;
	public static final int DURATION_VERY_SHORT = 0;
	public static final String EXTRA_CALL_BACK_NUMBER = "android.telecom.extra.CALL_BACK_NUMBER";
	public static final String EXTRA_CALL_DISCONNECT_CAUSE = "android.telecom.extra.CALL_DISCONNECT_CAUSE";
	public static final String EXTRA_CALL_DISCONNECT_MESSAGE = "android.telecom.extra.CALL_DISCONNECT_MESSAGE";
	public static final String EXTRA_CALL_DURATION = "android.telecom.extra.CALL_DURATION";
	public static final String EXTRA_CALL_LOG_URI = "android.telecom.extra.CALL_LOG_URI";
	public static final String EXTRA_CALL_NETWORK_TYPE = "android.telecom.extra.CALL_NETWORK_TYPE";
	public static final String EXTRA_CALL_SUBJECT = "android.telecom.extra.CALL_SUBJECT";
	public static final String EXTRA_CHANGE_DEFAULT_DIALER_PACKAGE_NAME = "android.telecom.extra.CHANGE_DEFAULT_DIALER_PACKAGE_NAME";
	public static final String EXTRA_DEFAULT_CALL_SCREENING_APP_COMPONENT_NAME = "android.telecom.extra.DEFAULT_CALL_SCREENING_APP_COMPONENT_NAME";
	public static final String EXTRA_DISCONNECT_CAUSE = "android.telecom.extra.DISCONNECT_CAUSE";
	public static final String EXTRA_HANDLE = "android.telecom.extra.HANDLE";
	public static final String EXTRA_HAS_PICTURE = "android.telecom.extra.HAS_PICTURE";
	public static final String EXTRA_INCOMING_CALL_EXTRAS = "android.telecom.extra.INCOMING_CALL_EXTRAS";
	public static final String EXTRA_INCOMING_VIDEO_STATE = "android.telecom.extra.INCOMING_VIDEO_STATE";
	public static final String EXTRA_IS_DEFAULT_CALL_SCREENING_APP = "android.telecom.extra.IS_DEFAULT_CALL_SCREENING_APP";
	public static final String EXTRA_LOCATION = "android.telecom.extra.LOCATION";
	public static final String EXTRA_NOTIFICATION_COUNT = "android.telecom.extra.NOTIFICATION_COUNT";
	public static final String EXTRA_NOTIFICATION_PHONE_NUMBER = "android.telecom.extra.NOTIFICATION_PHONE_NUMBER";
	public static final String EXTRA_OUTGOING_CALL_EXTRAS = "android.telecom.extra.OUTGOING_CALL_EXTRAS";
	public static final String EXTRA_OUTGOING_PICTURE = "android.telecom.extra.OUTGOING_PICTURE";
	public static final String EXTRA_PHONE_ACCOUNT_HANDLE = "android.telecom.extra.PHONE_ACCOUNT_HANDLE";
	public static final String EXTRA_PICTURE_URI = "android.telecom.extra.PICTURE_URI";
	public static final String EXTRA_PRIORITY = "android.telecom.extra.PRIORITY";
	public static final String EXTRA_START_CALL_WITH_RTT = "android.telecom.extra.START_CALL_WITH_RTT";
	public static final String EXTRA_START_CALL_WITH_SPEAKERPHONE = "android.telecom.extra.START_CALL_WITH_SPEAKERPHONE";
	public static final String EXTRA_START_CALL_WITH_VIDEO_STATE = "android.telecom.extra.START_CALL_WITH_VIDEO_STATE";
	public static final String EXTRA_USE_ASSISTED_DIALING = "android.telecom.extra.USE_ASSISTED_DIALING";
	public static final String GATEWAY_ORIGINAL_ADDRESS = "android.telecom.extra.GATEWAY_ORIGINAL_ADDRESS";
	public static final String GATEWAY_PROVIDER_PACKAGE = "android.telecom.extra.GATEWAY_PROVIDER_PACKAGE";
	public static final String METADATA_INCLUDE_EXTERNAL_CALLS = "android.telecom.INCLUDE_EXTERNAL_CALLS";
	public static final String METADATA_INCLUDE_SELF_MANAGED_CALLS = "android.telecom.INCLUDE_SELF_MANAGED_CALLS";
	public static final String METADATA_IN_CALL_SERVICE_CAR_MODE_UI = "android.telecom.IN_CALL_SERVICE_CAR_MODE_UI";
	public static final String METADATA_IN_CALL_SERVICE_RINGING = "android.telecom.IN_CALL_SERVICE_RINGING";
	public static final String METADATA_IN_CALL_SERVICE_UI = "android.telecom.IN_CALL_SERVICE_UI";
	public static final int PRESENTATION_ALLOWED = 1;
	public static final int PRESENTATION_PAYPHONE = 4;
	public static final int PRESENTATION_RESTRICTED = 2;
	public static final int PRESENTATION_UNAVAILABLE = 5;
	public static final int PRIORITY_NORMAL = 0;
	public static final int PRIORITY_URGENT = 1;

	/* AOSP: null without ITelecomService */
	public String getDefaultDialerPackage() {
		android.content.Context context = android.app.ActivityThread.currentApplication();
		return context != null && android.app.role.RoleManager.atlIsDialer(context) ? context.getPackageName() : null;
	}

	/* the methods below are AOSP's with getTelecomService() == null: "if (service != null)" skips the call */
	public void registerPhoneAccount(PhoneAccount account) {}

	public void unregisterPhoneAccount(PhoneAccountHandle accountHandle) {}

	public void addNewIncomingCall(PhoneAccountHandle phoneAccount, android.os.Bundle extras) {}

	/* AOSP placeCall() -> TelecomServiceImpl.placeCall(): CALL_PHONE (or CALL_PRIVILEGED), else SecurityException; then
	 * Telecom places the call. ATL hands the number to the desktop's dialer (tel: link, OpenURI portal), as an
	 * ACTION_CALL intent (Context.startActivity()) */
	public void placeCall(android.net.Uri address, android.os.Bundle extras) {
		android.content.Context context = android.app.ActivityThread.currentApplication();
		if (context.checkSelfPermission(android.Manifest.permission.CALL_PHONE) != android.content.pm.PackageManager.PERMISSION_GRANTED
		    && context.checkSelfPermission("android.permission.CALL_PRIVILEGED") != android.content.pm.PackageManager.PERMISSION_GRANTED)
			throw new SecurityException("Package " + context.getPackageName() + " is not allowed to place phone calls");
		if (address == null) {
			android.util.Log.w("TelecomManager", "Cannot place call to empty address.");
			return;
		}
		android.app.Activity.nativeOpenURI(android.app.ContextImpl.desktopUri(address));
	}

	/* public extras keys of android.telecom.TelecomManager (values as in the SDK documentation) */
	public static final String EXTRA_INCOMING_CALL_ADDRESS = "android.telecom.extra.INCOMING_CALL_ADDRESS";
	public static final String EXTRA_UNKNOWN_CALL_HANDLE = "android.telecom.extra.UNKNOWN_CALL_HANDLE";

	/* more methods with getTelecomService() == null (defaults written from knowledge of AOSP TelecomManager: the
	 * Telecom sources are not in the local AOSP copy): isInCall/endCall false, no accounts, nothing to cancel */
	public boolean isInCall() {
		return false;
	}

	public boolean endCall() {
		return false;
	}

	/**
	 * Returns whether TTY is supported on this device.
	 */
	/* AOSP isTtySupported(): false when getTelecomService() is null */
	public boolean isTtySupported() {
		return false;
	}

	public PhoneAccount getPhoneAccount(PhoneAccountHandle account) {
		return null;
	}

	public java.util.List<PhoneAccountHandle> getCallCapablePhoneAccounts() {
		return new java.util.ArrayList<PhoneAccountHandle>();
	}

	public java.util.List<PhoneAccountHandle> getOwnSelfManagedPhoneAccounts() {
		return new java.util.ArrayList<PhoneAccountHandle>();
	}

	public PhoneAccountHandle getDefaultOutgoingPhoneAccount(String uriScheme) {
		return null;
	}

	public void cancelMissedCallsNotification() {}
	public boolean isIncomingCallPermitted(PhoneAccountHandle phoneAccountHandle) {
		return false;
	}

	public boolean isOutgoingCallPermitted(PhoneAccountHandle phoneAccountHandle) {
		return false;
	}

	/* AOSP: null checks, then IllegalStateException when getTelecomService() is null */
	public void addCall(CallAttributes callAttributes, Executor executor, OutcomeReceiver<CallControl, CallException> pendingControl, CallControlCallback handshakes, CallEventCallback events) {
		Objects.requireNonNull(callAttributes);
		Objects.requireNonNull(executor);
		Objects.requireNonNull(pendingControl);
		Objects.requireNonNull(handshakes);
		Objects.requireNonNull(events);
		throw new IllegalStateException("Telecom service is not present");
	}

	/* AOSP TelecomManager.PRESENTATION_UNKNOWN */
	public static final int PRESENTATION_UNKNOWN = 3;

	public void acceptRingingCall() {}

	public void acceptRingingCall(int videoState) {}

	public boolean isInManagedCall() {
		return false;
	}

	/* as above, without a telecom service */
	public boolean handleMmi(String dialString) {
		return false;
	}

	public boolean handleMmi(String dialString, PhoneAccountHandle accountHandle) {
		return false;
	}

	public android.content.Intent createManageBlockedNumbersIntent() {
		return null;
	}

	public String getVoiceMailNumber(PhoneAccountHandle accountHandle) {
		return null;
	}

	public String getLine1Number(PhoneAccountHandle accountHandle) {
		return null;
	}

	public boolean isVoiceMailNumber(PhoneAccountHandle accountHandle, String number) {
		return false;
	}

	public void silenceRinger() {}
}
