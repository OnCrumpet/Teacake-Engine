package android.hardware.usb;

import java.util.HashMap;

public class UsbManager {
	// constants of API 36 that native code and reflection look up by name
	public static final String ACTION_USB_ACCESSORY_ATTACHED = "android.hardware.usb.action.USB_ACCESSORY_ATTACHED";
	public static final String ACTION_USB_ACCESSORY_DETACHED = "android.hardware.usb.action.USB_ACCESSORY_DETACHED";
	public static final String ACTION_USB_DEVICE_ATTACHED = "android.hardware.usb.action.USB_DEVICE_ATTACHED";
	public static final String ACTION_USB_DEVICE_DETACHED = "android.hardware.usb.action.USB_DEVICE_DETACHED";
	public static final String EXTRA_ACCESSORY = "accessory";
	public static final String EXTRA_DEVICE = "device";
	public static final String EXTRA_PERMISSION_GRANTED = "permission";

	public HashMap getDeviceList() {
		return new HashMap();
	}

	/* AOSP hasPermission(UsbDevice): false without the USB service (mService == null) */
	public boolean hasPermission(UsbDevice device) {
		return false;
	}

	/* AOSP hasPermission(UsbAccessory): false without the USB service (mService == null) */
	public boolean hasPermission(UsbAccessory accessory) {
		return false;
	}

	/* AOSP openDevice(): the USB service gives no file descriptor for a device it does not list -> null */
	public UsbDeviceConnection openDevice(UsbDevice device) {
		device.getDeviceName();
		return null;
	}

	/* AOSP requestPermission(): the USB service ignores devices/accessories it does not know and sends no result */
	public void requestPermission(UsbDevice device, android.app.PendingIntent pi) {}

	public void requestPermission(UsbAccessory accessory, android.app.PendingIntent pi) {}

	/* AOSP getAccessoryList(): null when no accessory is attached */
	public UsbAccessory[] getAccessoryList() {
		return null;
	}

	public android.os.ParcelFileDescriptor openAccessory(UsbAccessory accessory) {
		return null;
	}
}
