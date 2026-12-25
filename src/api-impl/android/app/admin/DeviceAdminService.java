package android.app.admin;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;

/** AOSP DeviceAdminService: the system binds to it for a device owner; it has no methods of its own. */
public class DeviceAdminService extends Service {
	private final Binder mBinder = new Binder();

	public DeviceAdminService() {}

	@Override
	public final IBinder onBind(Intent intent) {
		return mBinder;
	}
}
