package android.companion;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.IntentSender;
import android.content.SharedPreferences;
import android.net.MacAddress;
import android.os.Handler;
import android.os.Parcelable;
import android.widget.ArrayAdapter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.concurrent.Executor;

/* AOSP's CompanionDeviceManager without its system service: watch apps ask it for the one device they are to work with
 * instead of for the right to see all of them. The question is a dialog over the activity that starts the IntentSender,
 * and the answers are kept in the app's own data. There are no other apps to manage the devices of, so the parts for
 * the system (transports, permission sync, all associations) are left out. */
public final class CompanionDeviceManager {
	public static final int RESULT_OK = -1;
	public static final int RESULT_CANCELED = 0;
	public static final int RESULT_USER_REJECTED = 1;
	public static final int RESULT_DISCOVERY_TIMEOUT = 2;
	public static final int RESULT_INTERNAL_ERROR = 3;
	public static final int RESULT_SECURITY_ERROR = 4;

	public static final int FLAG_CALL_METADATA = 1;

	@Deprecated
	public static final String EXTRA_DEVICE = "android.companion.extra.DEVICE";
	public static final String EXTRA_ASSOCIATION = "android.companion.extra.ASSOCIATION";

	public abstract static class Callback {
		@Deprecated
		public void onDeviceFound(IntentSender intentSender) {}

		public void onAssociationPending(IntentSender intentSender) {
			onDeviceFound(intentSender);
		}

		public void onAssociationCreated(AssociationInfo associationInfo) {}

		public abstract void onFailure(CharSequence error);

		public void onFailure(int errorCode, CharSequence error) {}
	}

	private final Context mContext;

	/** @hide */
	public CompanionDeviceManager(Context context) {
		mContext = context;
	}

	public void associate(AssociationRequest request, Callback callback, Handler handler) {
		final Handler target = handler != null ? handler : new Handler(android.os.Looper.getMainLooper());
		associate(request, (Executor)target::post, callback);
	}

	public void associate(AssociationRequest request, Executor executor, Callback callback) {
		Objects.requireNonNull(request, "Request cannot be null");
		Objects.requireNonNull(executor, "Executor cannot be null");
		Objects.requireNonNull(callback, "Callback cannot be null");
		PendingIntent question = PendingIntent.forPrompt((activity, result) -> new Question(activity, request, result, executor, callback).show());
		executor.execute(() -> callback.onAssociationPending(question.getIntentSender()));
	}

	/* the question goes away with its activity */
	public IntentSender buildAssociationCancellationIntent() {
		return PendingIntent.forPrompt((activity, result) -> result.onResult(RESULT_OK, null)).getIntentSender();
	}

	@Deprecated
	public List<String> getAssociations() {
		List<String> addresses = new ArrayList<>();
		for (AssociationInfo association : getMyAssociations())
			if (!association.isSelfManaged())
				addresses.add(association.getDeviceMacAddressAsString());
		return addresses;
	}

	public List<AssociationInfo> getMyAssociations() {
		List<AssociationInfo> associations = new ArrayList<>();
		for (Map.Entry<String, ?> entry : new TreeMap<>(store().getAll()).entrySet()) {
			// "<time>\n<1 self-managed/0>\n<address>\n<profile>\n<name>"
			String[] value = String.valueOf(entry.getValue()).split("\n", 5);
			if (value.length < 5)
				continue;
			associations.add(association(Integer.parseInt(entry.getKey()), Long.parseLong(value[0]), value[1].equals("1"),
			                             value[2].isEmpty() ? null : value[2], value[3].isEmpty() ? null : value[3], value[4].isEmpty() ? null : value[4]));
		}
		return associations;
	}

	@Deprecated
	public void disassociate(String deviceMacAddress) {
		for (AssociationInfo association : getMyAssociations())
			if (deviceMacAddress.equalsIgnoreCase(association.getDeviceMacAddressAsString()))
				disassociate(association.getId());
	}

	public void disassociate(int associationId) {
		store().edit().remove(Integer.toString(associationId)).apply();
	}

	/* the apps read the desktop's notifications with the same setting (NotificationListenerService) */
	public void requestNotificationAccess(ComponentName component) {
		mContext.startActivity(new Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
	}

	@Deprecated
	public boolean hasNotificationAccess(ComponentName component) {
		String enabled = android.provider.Settings.Secure.getString(mContext.getContentResolver(), "enabled_notification_listeners");
		return enabled != null && enabled.contains(component.flattenToString());
	}

	/* hints for the system, which would wake the app's CompanionDeviceService when the device comes near */
	@Deprecated
	public void startObservingDevicePresence(String deviceAddress) throws DeviceNotAssociatedException {
		requireAssociation(deviceAddress);
	}

	@Deprecated
	public void stopObservingDevicePresence(String deviceAddress) throws DeviceNotAssociatedException {
		requireAssociation(deviceAddress);
	}

	public void startObservingDevicePresence(ObservingDevicePresenceRequest request) {
		Objects.requireNonNull(request, "request cannot be null");
	}

	public void stopObservingDevicePresence(ObservingDevicePresenceRequest request) {
		Objects.requireNonNull(request, "request cannot be null");
	}

	public void notifyDeviceAppeared(int associationId) {}

	public void notifyDeviceDisappeared(int associationId) {}

	public void enableSystemDataSyncForTypes(int associationId, int flags) {}

	public void disableSystemDataSyncForTypes(int associationId, int flags) {}

	public boolean isPermissionTransferUserConsented(int associationId) {
		return false;
	}

	public boolean removeBond(int associationId) {
		return false;
	}

	private void requireAssociation(String address) {
		for (String known : getAssociations())
			if (known.equalsIgnoreCase(address))
				return;
		throw new DeviceNotAssociatedException("App " + mContext.getPackageName() + " is not associated with device " + address);
	}

	private SharedPreferences store() {
		return mContext.getApplicationContext().getSharedPreferences("atl_companion_devices", Context.MODE_PRIVATE);
	}

	private AssociationInfo association(int id, long time, boolean selfManaged, String address, String profile, String name) {
		return new AssociationInfo(id, 0, mContext.getPackageName(), address != null ? MacAddress.fromString(address) : null, name, profile, null, selfManaged, false, false, false, time, Long.MAX_VALUE, 0, null, null);
	}

	private AssociationInfo add(AssociationRequest request, String address, String name) {
		int id = 1;
		for (AssociationInfo known : getMyAssociations()) {
			if (address != null && address.equalsIgnoreCase(known.getDeviceMacAddressAsString()))
				return known;
			id = Math.max(id, known.getId() + 1);
		}
		long time = System.currentTimeMillis();
		String profile = request.getDeviceProfile();
		name = name != null ? name.replace('\n', ' ') : null;
		store().edit().putString(Integer.toString(id), time + "\n" + (request.isSelfManaged() ? 1 : 0) + "\n" + (address != null ? address : "") + "\n" + (profile != null ? profile : "") + "\n" + (name != null ? name : "")).apply();
		return association(id, time, request.isSelfManaged(), address, profile, name);
	}

	/* the dialog, in the place of the system's CompanionAssociationActivity: the devices that the request's filters let
	 * through, as they are found */
	private final class Question extends ScanCallback {
		final Activity activity;
		final AssociationRequest request;
		final PendingIntent.PromptResult result;
		final Executor executor;
		final Callback callback;
		final List<Parcelable> devices = new ArrayList<>(); // BluetoothDevice or ScanResult
		final List<String> addresses = new ArrayList<>();
		final BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
		ArrayAdapter<String> list;
		BluetoothLeScanner scanner;
		boolean registered, done;

		final BroadcastReceiver receiver = new BroadcastReceiver() {
			@Override
			public void onReceive(Context context, Intent intent) {
				BluetoothDevice device = (BluetoothDevice)intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
				if (device != null)
					found(device);
			}
		};

		Question(Activity activity, AssociationRequest request, PendingIntent.PromptResult result, Executor executor, Callback callback) {
			this.activity = activity;
			this.request = request;
			this.result = result;
			this.executor = executor;
			this.callback = callback;
		}

		void show() {
			CharSequence app = mContext.getApplicationInfo().loadLabel(mContext.getPackageManager());
			AlertDialog.Builder dialog = new AlertDialog.Builder(activity)
			                                 .setNegativeButton(android.R.string.cancel, (d, which) -> d.cancel())
			                                 .setOnCancelListener(d -> refuse());
			if (request.isSelfManaged()) {
				dialog.setTitle(app)
				    .setMessage(request.getDisplayName())
				    .setPositiveButton(android.R.string.ok, (d, which) -> accept(null, null, request.getDisplayName()))
				    .show();
				return;
			}
			list = new ArrayAdapter<>(activity, android.R.layout.simple_list_item_1);
			dialog.setTitle(app).setAdapter(list, (d, which) -> choose(which)).show();
			if (adapter == null)
				return;
			for (BluetoothDevice device : adapter.getBondedDevices())
				found(device);
			activity.registerReceiver(receiver, new IntentFilter(BluetoothDevice.ACTION_FOUND));
			registered = true;
			adapter.startDiscovery();
			scanner = adapter.getBluetoothLeScanner();
			if (scanner != null)
				scanner.startScan(this);
		}

		@Override
		public void onScanResult(int callbackType, ScanResult scan) {
			activity.runOnUiThread(() -> found(scan));
		}

		@SuppressWarnings({"unchecked", "rawtypes"})
		void found(Parcelable device) {
			boolean matches = request.getDeviceFilters().isEmpty();
			for (DeviceFilter filter : request.getDeviceFilters()) {
				boolean le = filter.getMediumType() == DeviceFilter.MEDIUM_TYPE_BLUETOOTH_LE;
				if (le == (device instanceof ScanResult) && filter.getMediumType() != DeviceFilter.MEDIUM_TYPE_WIFI)
					matches |= filter.matches(device);
			}
			BluetoothDevice bluetooth = device instanceof ScanResult ? ((ScanResult)device).getDevice() : (BluetoothDevice)device;
			if (!matches || done || addresses.contains(bluetooth.getAddress()))
				return;
			devices.add(device);
			addresses.add(bluetooth.getAddress());
			list.add(name(bluetooth));
		}

		String name(BluetoothDevice device) {
			return device.getName() != null ? device.getName() : device.getAddress();
		}

		void choose(int which) {
			Parcelable device = devices.get(which);
			accept(device, addresses.get(which), list.getItem(which));
		}

		void accept(Parcelable device, String address, CharSequence name) {
			stop();
			AssociationInfo association = add(request, address != null ? address.toLowerCase(java.util.Locale.ROOT) : null, name != null ? name.toString() : null);
			Intent data = new Intent().putExtra(EXTRA_ASSOCIATION, association);
			if (device != null)
				data.putExtra(EXTRA_DEVICE, device);
			executor.execute(() -> callback.onAssociationCreated(association));
			result.onResult(RESULT_OK, data);
		}

		void refuse() {
			stop();
			executor.execute(() -> {
				callback.onFailure("user_rejected");
				callback.onFailure(RESULT_USER_REJECTED, "user_rejected");
			});
			result.onResult(RESULT_USER_REJECTED, null);
		}

		void stop() {
			done = true;
			if (registered)
				activity.unregisterReceiver(receiver);
			registered = false;
			if (scanner != null)
				scanner.stopScan(this);
			if (adapter != null)
				adapter.cancelDiscovery();
		}
	}
}
