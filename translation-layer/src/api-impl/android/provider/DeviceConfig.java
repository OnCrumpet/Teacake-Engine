package android.provider;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;

/** @hide AOSP's settings that Google changes on phones from afar. Nobody does here, so each has its default. */
public final class DeviceConfig {
	public interface OnPropertiesChangedListener {
		void onPropertiesChanged(Properties properties);
	}

	public static class Properties {
		private final String namespace;
		private final Map<String, String> map;

		public Properties(String namespace, Map<String, String> keyValueMap) {
			this.namespace = namespace;
			this.map = keyValueMap != null ? new HashMap<>(keyValueMap) : new HashMap<>();
		}

		public String getNamespace() {
			return namespace;
		}

		public Set<String> getKeyset() {
			return Collections.unmodifiableSet(map.keySet());
		}

		public String getString(String name, String defaultValue) {
			String value = map.get(name);
			return value != null ? value : defaultValue;
		}

		public boolean getBoolean(String name, boolean defaultValue) {
			String value = map.get(name);
			return value != null ? Boolean.parseBoolean(value) : defaultValue;
		}

		public int getInt(String name, int defaultValue) {
			return (int)getLong(name, defaultValue);
		}

		public long getLong(String name, long defaultValue) {
			try {
				return map.containsKey(name) ? Long.parseLong(map.get(name)) : defaultValue;
			} catch (NumberFormatException e) {
				return defaultValue;
			}
		}

		public float getFloat(String name, float defaultValue) {
			try {
				return map.containsKey(name) ? Float.parseFloat(map.get(name)) : defaultValue;
			} catch (NumberFormatException e) {
				return defaultValue;
			}
		}
	}

	private DeviceConfig() {}

	public static String getProperty(String namespace, String name) {
		return null;
	}

	public static Properties getProperties(String namespace, String... names) {
		return new Properties(namespace, null);
	}

	public static String getString(String namespace, String name, String defaultValue) {
		return defaultValue;
	}

	public static boolean getBoolean(String namespace, String name, boolean defaultValue) {
		return defaultValue;
	}

	public static int getInt(String namespace, String name, int defaultValue) {
		return defaultValue;
	}

	public static long getLong(String namespace, String name, long defaultValue) {
		return defaultValue;
	}

	public static float getFloat(String namespace, String name, float defaultValue) {
		return defaultValue;
	}

	public static boolean setProperty(String namespace, String name, String value, boolean makeDefault) {
		return false;
	}

	public static void addOnPropertiesChangedListener(String namespace, Executor executor, OnPropertiesChangedListener listener) {}

	public static void removeOnPropertiesChangedListener(OnPropertiesChangedListener listener) {}
}
