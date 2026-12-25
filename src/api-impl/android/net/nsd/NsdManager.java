/*
 * Copyright (C) 2021 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */


package android.net.nsd;

import android.net.Network;
import android.net.NetworkRequest;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;

/**
 * The public API of AOSP 14 NsdManager (packages/modules/Connectivity), on ATL's own {@link MulticastDns}.
 */
public final class NsdManager {
	public static final String ACTION_NSD_STATE_CHANGED = "android.net.nsd.STATE_CHANGED";
	public static final String EXTRA_NSD_STATE = "nsd_state";
	public static final int NSD_STATE_DISABLED = 1;
	public static final int NSD_STATE_ENABLED = 2;
	public static final int PROTOCOL_DNS_SD = 0x0001;

	public static final int FAILURE_INTERNAL_ERROR = 0;
	public static final int FAILURE_ALREADY_ACTIVE = 3;
	public static final int FAILURE_MAX_LIMIT = 4;
	public static final int FAILURE_OPERATION_NOT_RUNNING = 5;
	public static final int FAILURE_BAD_PARAMETERS = 6;

	public interface DiscoveryListener {
		public void onStartDiscoveryFailed(String serviceType, int errorCode);
		public void onStopDiscoveryFailed(String serviceType, int errorCode);
		public void onDiscoveryStarted(String serviceType);
		public void onDiscoveryStopped(String serviceType);
		public void onServiceFound(NsdServiceInfo serviceInfo);
		public void onServiceLost(NsdServiceInfo serviceInfo);
	}

	public interface RegistrationListener {
		public void onRegistrationFailed(NsdServiceInfo serviceInfo, int errorCode);
		public void onUnregistrationFailed(NsdServiceInfo serviceInfo, int errorCode);
		public void onServiceRegistered(NsdServiceInfo serviceInfo);
		public void onServiceUnregistered(NsdServiceInfo serviceInfo);
	}

	public interface ResolveListener {
		void onResolveFailed(NsdServiceInfo serviceInfo, int errorCode);
		void onServiceResolved(NsdServiceInfo serviceInfo);
		default void onResolutionStopped(NsdServiceInfo serviceInfo) {}
		default void onStopResolutionFailed(NsdServiceInfo serviceInfo, int errorCode) {}
	}

	public interface ServiceInfoCallback {
		void onServiceInfoCallbackRegistrationFailed(int errorCode);
		void onServiceUpdated(NsdServiceInfo serviceInfo);
		void onServiceLost();
		void onServiceInfoCallbackUnregistered();
	}

	/* AOSP delivers the answers of NsdService from its ServiceHandler on the main looper */
	private final Handler mHandler = new Handler(Looper.getMainLooper());

	private void answer(Executor executor, Runnable r) {
		mHandler.post(new Runnable() {
			@Override
			public void run() {
				executor.execute(r);
			}
		});
	}

	private static final Executor DIRECT = new Executor() {
		@Override
		public void execute(Runnable r) {
			r.run();
		}
	};

	private static void checkProtocol(int protocolType) {
		if (protocolType != PROTOCOL_DNS_SD)
			throw new IllegalArgumentException("Unsupported protocol");
	}

	public void registerService(NsdServiceInfo serviceInfo, int protocolType, RegistrationListener listener) {
		registerService(serviceInfo, protocolType, DIRECT, listener);
	}

	/* the requests by their listeners (NsdManager.mListenerMap): one per listener */
	private static final Map<Object, Request> requests = new HashMap<>();

	private abstract class Request implements MulticastDns.Watcher {
		final MulticastDns dns = MulticastDns.get();
		final Object listener;
		final Executor executor;
		private boolean over;
		private int asked;
		private final Runnable askAgain = this::askAgain;

		Request(Object listener, Executor executor) {
			this.listener = Objects.requireNonNull(listener, "listener cannot be null");
			this.executor = Objects.requireNonNull(executor, "Executor cannot be null");
			synchronized (requests) {
				if (requests.containsKey(listener))
					throw new IllegalArgumentException("listener already in use");
				requests.put(listener, this);
			}
		}

		final void later(Runnable r) {
			dns.handler.post(() -> {
				if (!over)
					r.run();
			});
		}

		/* on the thread of MulticastDns: false if there is no network for it */
		final boolean watch() {
			try {
				dns.watch(this);
				askAgain();
				return true;
			} catch (IOException e) {
				Log.w("NsdManager", "no multicast DNS", e);
				return false;
			}
		}

		/* RFC 6762, 5.2: with growing pauses */
		private void askAgain() {
			if (over)
				return;
			ask();
			changed();
			if (!over)
				dns.handler.postDelayed(askAgain, Math.min(1000L << 2 * asked++, 600000));
		}

		void ask() {}

		@Override
		public void changed() {}

		final void end() {
			over = true;
			dns.handler.removeCallbacks(askAgain);
			dns.unwatch(this);
			synchronized (requests) {
				requests.remove(listener);
			}
		}
	}

	private static <T extends Request> T request(Object listener, Class<T> type) {
		Objects.requireNonNull(listener, "listener cannot be null");
		synchronized (requests) {
			Request request = requests.get(listener);
			if (!type.isInstance(request))
				throw new IllegalArgumentException("listener not registered");
			return type.cast(request);
		}
	}

	/* "_http._tcp", "_http._tcp.", "._http._tcp" or "_http._tcp,_sub1,_sub2" */
	private static MulticastDns.Name typeName(String serviceType) {
		return MulticastDns.Name.parse(serviceType.split(",")[0], "local");
	}

	private final class Registration extends Request {
		final NsdServiceInfo info;
		MulticastDns.Offer offer;

		Registration(NsdServiceInfo serviceInfo, Executor executor, RegistrationListener listener) {
			super(listener, executor);
			info = new NsdServiceInfo(serviceInfo);
			later(() -> {
				Set<String> subtypes = new HashSet<>(info.getSubtypes());
				String[] type = info.getServiceType().split(",");
				subtypes.addAll(Arrays.asList(type).subList(1, type.length));
				offer = new MulticastDns.Offer(typeName(type[0]), subtypes, info.getServiceName(), info.getPort(), info.getTxtRecord());
				dns.offer(offer, new MulticastDns.Offered() {
					@Override
					public void offered(String name) {
						NsdServiceInfo registered = new NsdServiceInfo();
						registered.setServiceName(name);
						answer(executor, () -> listener.onServiceRegistered(registered));
					}

					@Override
					public void failed() {
						end();
						answer(executor, () -> listener.onRegistrationFailed(info, FAILURE_INTERNAL_ERROR));
					}
				});
			});
		}
	}

	public void registerService(final NsdServiceInfo serviceInfo, int protocolType, Executor executor, final RegistrationListener listener) {
		Objects.requireNonNull(serviceInfo, "NsdServiceInfo cannot be null");
		Objects.requireNonNull(listener, "listener cannot be null");
		checkProtocol(protocolType);
		/* AOSP checkServiceInfo() */
		if (TextUtils.isEmpty(serviceInfo.getServiceName()) || TextUtils.isEmpty(serviceInfo.getServiceType()))
			throw new IllegalArgumentException("Service name or service type cannot be empty");
		if (serviceInfo.getPort() < 0 || serviceInfo.getPort() == 0 && TextUtils.isEmpty(serviceInfo.getHostname()))
			throw new IllegalArgumentException("Invalid port");
		new Registration(serviceInfo, executor, listener);
	}

	/* AOSP NsdManager.registerService(AdvertisingRequest, Executor, RegistrationListener) */
	public void registerService(AdvertisingRequest advertisingRequest, Executor executor, RegistrationListener listener) {
		registerService(advertisingRequest.getServiceInfo(), advertisingRequest.getProtocolType(), executor, listener);
	}

	public void unregisterService(RegistrationListener listener) {
		Registration registration = request(listener, Registration.class);
		registration.later(() -> {
			registration.end();
			if (registration.offer != null)
				registration.dns.withdraw(registration.offer);
			answer(registration.executor, () -> listener.onServiceUnregistered(registration.info));
		});
	}

	private final class Discovery extends Request {
		final String serviceType;
		private final MulticastDns.Name name;
		private final Set<MulticastDns.Name> found = new HashSet<>();

		Discovery(String serviceType, Executor executor, DiscoveryListener listener) {
			super(listener, executor);
			this.serviceType = serviceType;
			String[] type = serviceType.split(",");
			name = type.length < 2 ? typeName(serviceType) : typeName(type[0]).under("_sub").under(type[1]);
			later(() -> {
				answer(executor, () -> listener.onDiscoveryStarted(serviceType));
				// without a network Android finds nothing, but does not fail
				watch();
			});
		}

		@Override
		void ask() {
			dns.ask(name, MulticastDns.PTR);
		}

		@Override
		public void changed() {
			Set<MulticastDns.Name> now = new HashSet<>();
			for (MulticastDns.Record record : dns.records(name, MulticastDns.PTR))
				if (record.target.labels.length > 2)
					now.add(record.target);
			DiscoveryListener listener = (DiscoveryListener)this.listener;
			for (MulticastDns.Name each : new ArrayList<>(found)) {
				if (!now.contains(each)) {
					found.remove(each);
					answer(executor, () -> listener.onServiceLost(service(each)));
				}
			}
			for (MulticastDns.Name each : now)
				if (found.add(each))
					answer(executor, () -> listener.onServiceFound(service(each)));
		}

		/* NsdService.buildNsdServiceInfoFromMdnsEvent(): discovered types end with a dot */
		private NsdServiceInfo service(MulticastDns.Name each) {
			return new NsdServiceInfo(each.labels[0], String.join(".", Arrays.copyOfRange(each.labels, 1, each.labels.length - 1)) + ".");
		}
	}

	public void discoverServices(String serviceType, int protocolType, DiscoveryListener listener) {
		discoverServices(serviceType, protocolType, (Network)null, DIRECT, listener);
	}

	public void discoverServices(final String serviceType, int protocolType, Network network, Executor executor, final DiscoveryListener listener) {
		Objects.requireNonNull(listener, "listener cannot be null");
		if (TextUtils.isEmpty(serviceType))
			throw new IllegalArgumentException("Service type cannot be empty");
		checkProtocol(protocolType);
		new Discovery(serviceType, executor, listener);
	}

	/* AOSP NsdManager.discoverServices(DiscoveryRequest, Executor, DiscoveryListener) */
	public void discoverServices(DiscoveryRequest discoveryRequest, Executor executor, DiscoveryListener listener) {
		Objects.requireNonNull(discoveryRequest, "discoveryRequest cannot be null");
		discoverServices(discoveryRequest.getServiceType(), discoveryRequest.getProtocolType(), discoveryRequest.getNetwork(), executor, listener);
	}

	/* AOSP NsdManager.discoverServices(String, int, NetworkRequest, Executor, DiscoveryListener) */
	public void discoverServices(String serviceType, int protocolType, NetworkRequest networkRequest, Executor executor, DiscoveryListener listener) {
		Objects.requireNonNull(networkRequest, "NetworkRequest cannot be null");
		discoverServices(serviceType, protocolType, (Network)null, executor, listener);
	}

	public void stopServiceDiscovery(DiscoveryListener listener) {
		Discovery discovery = request(listener, Discovery.class);
		discovery.later(() -> {
			discovery.end();
			answer(discovery.executor, () -> listener.onDiscoveryStopped(discovery.serviceType));
		});
	}

	/* the address, port and TXT record of one service */
	private abstract class Lookup extends Request {
		final NsdServiceInfo wanted;
		final MulticastDns.Name name;

		Lookup(NsdServiceInfo serviceInfo, Executor executor, Object listener) {
			super(listener, executor);
			wanted = new NsdServiceInfo(serviceInfo);
			name = typeName(wanted.getServiceType()).under(wanted.getServiceName());
		}

		@Override
		void ask() {
			dns.ask(name, MulticastDns.SRV, MulticastDns.TXT);
			for (MulticastDns.Record service : dns.records(name, MulticastDns.SRV))
				dns.ask(service.target, MulticastDns.A, MulticastDns.AAAA);
		}

		private MulticastDns.Name askedFor;

		/* null if something is missing; the TXT record may be */
		final NsdServiceInfo result(boolean withoutText) {
			List<MulticastDns.Record> services = dns.records(name, MulticastDns.SRV);
			if (services.isEmpty())
				return null;
			MulticastDns.Record service = services.get(services.size() - 1);
			List<InetAddress> addresses = dns.addressesOf(service.target);
			if (addresses.isEmpty()) {
				if (!service.target.equals(askedFor)) {
					askedFor = service.target;
					dns.ask(service.target, MulticastDns.A, MulticastDns.AAAA);
				}
				return null;
			}
			List<MulticastDns.Record> texts = dns.records(name, MulticastDns.TXT);
			if (texts.isEmpty() && !withoutText)
				return null;
			NsdServiceInfo result = new NsdServiceInfo();
			result.setServiceName(name.labels[0]);
			// buildNsdServiceInfoFromMdnsEvent(): resolved types begin with a dot
			result.setServiceType("." + String.join(".", Arrays.copyOfRange(name.labels, 1, name.labels.length - 1)));
			result.setPort(service.port);
			result.setHostAddresses(addresses);
			result.setHostname(service.target.labels[0]);
			if (!texts.isEmpty())
				result.setTxtRecords(texts.get(texts.size() - 1).data);
			return result;
		}
	}

	private final class Resolution extends Lookup {
		Resolution(NsdServiceInfo serviceInfo, Executor executor, ResolveListener listener) {
			super(serviceInfo, executor, listener);
			later(() -> {
				if (!watch())
					give(null);
				dns.handler.postDelayed(() -> finish(true, false), 2000);
				dns.handler.postDelayed(() -> finish(true, true), 10000);
			});
		}

		private boolean done;

		@Override
		public void changed() {
			finish(false, false);
		}

		private void finish(boolean withoutText, boolean giveUp) {
			NsdServiceInfo result = done ? null : result(withoutText);
			if (!done && (result != null || giveUp))
				give(result);
		}

		private void give(NsdServiceInfo result) {
			done = true;
			ResolveListener listener = (ResolveListener)this.listener;
			later(() -> {
				end();
				answer(executor, () -> {
					if (result != null)
						listener.onServiceResolved(result);
					else
						listener.onResolveFailed(wanted, FAILURE_INTERNAL_ERROR);
				});
			});
		}
	}

	public void resolveService(NsdServiceInfo serviceInfo, ResolveListener listener) {
		resolveService(serviceInfo, DIRECT, listener);
	}

	private static void checkLookup(NsdServiceInfo serviceInfo) {
		Objects.requireNonNull(serviceInfo, "NsdServiceInfo cannot be null");
		if (TextUtils.isEmpty(serviceInfo.getServiceName()) || TextUtils.isEmpty(serviceInfo.getServiceType()))
			throw new IllegalArgumentException("Service name or service type cannot be empty");
	}

	public void resolveService(final NsdServiceInfo serviceInfo, Executor executor, final ResolveListener listener) {
		checkLookup(serviceInfo);
		new Resolution(serviceInfo, executor, listener);
	}

	public void stopServiceResolution(ResolveListener listener) {
		Resolution resolution = request(listener, Resolution.class);
		resolution.later(() -> {
			resolution.end();
			answer(resolution.executor, () -> listener.onResolutionStopped(resolution.wanted));
		});
	}

	private final class Following extends Lookup {
		private NsdServiceInfo last;

		Following(NsdServiceInfo serviceInfo, Executor executor, ServiceInfoCallback listener) {
			super(serviceInfo, executor, listener);
			later(this::watch);
		}

		@Override
		public void changed() {
			ServiceInfoCallback listener = (ServiceInfoCallback)this.listener;
			NsdServiceInfo now = result(false);
			if (now != null && (last == null || !now.toString().equals(last.toString()))) {
				last = now;
				answer(executor, () -> listener.onServiceUpdated(now));
			} else if (last != null && dns.records(name, MulticastDns.SRV).isEmpty()) {
				last = null;
				answer(executor, () -> listener.onServiceLost());
			}
		}
	}

	public void registerServiceInfoCallback(NsdServiceInfo serviceInfo, Executor executor, final ServiceInfoCallback listener) {
		checkLookup(serviceInfo);
		new Following(serviceInfo, executor, listener);
	}

	public void unregisterServiceInfoCallback(ServiceInfoCallback listener) {
		Following following = request(listener, Following.class);
		following.later(() -> {
			following.end();
			answer(following.executor, () -> listener.onServiceInfoCallbackUnregistered());
		});
	}
}
