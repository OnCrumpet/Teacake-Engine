package android.net.nsd;

import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Finding and offering services in the local network without a server: multicast DNS (RFC 6762) with DNS service
 * discovery (RFC 6763), what NsdManager stands for on Android. It shares its port with the desktop's Avahi and runs
 * only while an app asks for it. All but the receiving happens on one thread.
 */
final class MulticastDns {
	private static final String TAG = "MulticastDns";
	private static final int PORT = 5353, MAX_PACKET = 9000;
	static final int A = 1, PTR = 12, TXT = 16, AAAA = 28, SRV = 33, ANY = 255;
	private static final int CLASS_IN = 1, TOP_BIT = 0x8000; // cache-flush in answers, unicast wanted in questions
	private static final int TTL_HOST = 120, TTL_OTHER = 4500;

	/** a name as its labels: a service's name may contain dots */
	static final class Name {
		final String[] labels;
		private final String key;

		Name(String... labels) {
			this.labels = labels;
			key = String.join("\0", labels).toLowerCase(Locale.ROOT);
		}

		/** "_http._tcp" and the like, with or without dots at the ends */
		static Name parse(String dotted, String... more) {
			List<String> labels = new ArrayList<>();
			for (String label : dotted.split("\\."))
				if (!label.isEmpty())
					labels.add(label);
			labels.addAll(Arrays.asList(more));
			return new Name(labels.toArray(new String[0]));
		}

		Name under(String label) {
			String[] all = new String[labels.length + 1];
			all[0] = label;
			System.arraycopy(labels, 0, all, 1, labels.length);
			return new Name(all);
		}

		@Override
		public boolean equals(Object other) {
			return other instanceof Name && key.equals(((Name)other).key);
		}

		@Override
		public int hashCode() {
			return key.hashCode();
		}

		@Override
		public String toString() {
			return String.join(".", labels);
		}
	}

	static final class Record {
		final Name name;
		final int type;
		final int ttl; // seconds
		Name target; // PTR, SRV
		int port; // SRV
		byte[] data; // A, AAAA, TXT
		boolean shared; // several devices answer with their own (PTR)
		long expires;

		Record(Name name, int type, int ttl) {
			this.name = name;
			this.type = type;
			this.ttl = ttl;
			expires = SystemClock.elapsedRealtime() + ttl * 1000L;
			shared = type == PTR;
		}

		boolean sameData(Record other) {
			return port == other.port && Arrays.equals(data, other.data) && (target == null ? other.target == null : target.equals(other.target));
		}
	}

	/** something that wants to hear of every change of the known records */
	interface Watcher {
		void changed();
	}

	/** a service of this app */
	static final class Offer {
		final Name type;
		final Set<String> subtypes;
		final int port;
		final byte[] txt;
		Name name;
		boolean announced;

		Offer(Name type, Set<String> subtypes, String name, int port, byte[] txt) {
			this.type = type;
			this.subtypes = subtypes;
			this.name = type.under(name);
			this.port = port;
			this.txt = txt.length == 0 ? new byte[1] : txt;
		}
	}

	private static MulticastDns instance;

	static synchronized MulticastDns get() {
		if (instance == null)
			instance = new MulticastDns();
		return instance;
	}

	final Handler handler;
	private final InetSocketAddress group;
	private final Name host = new Name("Android-" + Long.toHexString(new Random().nextLong() & 0xffffffffffL), "local");
	private final Map<Name, List<Record>> known = new LinkedHashMap<>();
	private final Set<Watcher> watchers = new HashSet<>();
	private final List<Offer> offers = new ArrayList<>();
	private MulticastSocket socket;
	private List<NetworkInterface> interfaces = new ArrayList<>();
	private final Runnable expire = this::expire;

	private MulticastDns() {
		HandlerThread thread = new HandlerThread("mdns");
		thread.start();
		handler = new Handler(thread.getLooper());
		try {
			group = new InetSocketAddress(InetAddress.getByAddress(new byte[] {(byte)224, 0, 0, (byte)251}), PORT);
		} catch (IOException e) {
			throw new AssertionError(e);
		}
	}

	/* ---- the socket, open while it is needed ---- */

	private void open() throws IOException {
		if (socket != null)
			return;
		MulticastSocket socket = new MulticastSocket(PORT);
		socket.setTimeToLive(255);
		interfaces = new ArrayList<>();
		NetworkInterface loopback = null;
		for (NetworkInterface each : Collections.list(NetworkInterface.getNetworkInterfaces())) {
			if (!each.isUp() || each.isPointToPoint() || !hasIPv4(each))
				continue;
			if (each.isLoopback())
				loopback = each;
			else if (each.supportsMulticast())
				join(socket, each);
		}
		if (interfaces.isEmpty() && loopback != null)
			join(socket, loopback); // no network: at least the programs of this computer
		this.socket = socket;
		Thread receiver = new Thread(() -> receive(socket), "mdns-receive");
		receiver.setDaemon(true);
		receiver.start();
	}

	private static boolean hasIPv4(NetworkInterface each) {
		for (InetAddress address : Collections.list(each.getInetAddresses()))
			if (address instanceof Inet4Address)
				return true;
		return false;
	}

	private void join(MulticastSocket socket, NetworkInterface each) {
		try {
			socket.joinGroup(group, each);
			interfaces.add(each);
		} catch (IOException e) {
			Log.w(TAG, "no multicast on " + each.getName() + ": " + e.getMessage());
		}
	}

	private void closeIfUnused() {
		if (!watchers.isEmpty() || !offers.isEmpty() || socket == null)
			return;
		socket.close();
		socket = null;
		known.clear();
		handler.removeCallbacks(expire);
	}

	private void receive(MulticastSocket socket) {
		byte[] buffer = new byte[MAX_PACKET];
		while (!socket.isClosed()) {
			DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
			try {
				socket.receive(packet);
			} catch (IOException e) {
				if (!socket.isClosed())
					Log.w(TAG, "receiving ended", e);
				return;
			}
			byte[] message = Arrays.copyOf(buffer, packet.getLength());
			InetSocketAddress from = (InetSocketAddress)packet.getSocketAddress();
			handler.post(() -> {
				if (this.socket != socket)
					return;
				try {
					read(message, from);
				} catch (RuntimeException e) { // whatever is wrong in a message from the network
					Log.w(TAG, "broken message from " + from + ": " + e);
				}
			});
		}
	}

	private void send(byte[] message, NetworkInterface each, InetSocketAddress to) {
		try {
			if (each != null)
				socket.setNetworkInterface(each);
			socket.send(new DatagramPacket(message, message.length, to));
		} catch (IOException e) {
			Log.w(TAG, "sending failed: " + e.getMessage());
		}
	}

	/* ---- messages ---- */

	private static final class Writer {
		final ByteArrayOutputStream out = new ByteArrayOutputStream();

		void u16(int value) {
			out.write(value >> 8);
			out.write(value);
		}

		void name(Name name) {
			for (String label : name.labels) {
				byte[] bytes = label.getBytes(StandardCharsets.UTF_8);
				int length = Math.min(bytes.length, 63);
				out.write(length);
				out.write(bytes, 0, length);
			}
			out.write(0);
		}

		void header(int id, int flags, int questions, int answers) {
			u16(id);
			u16(flags);
			u16(questions);
			u16(answers);
			u16(0);
			u16(0);
		}

		void record(Record record, boolean legacy) {
			name(record.name);
			u16(record.type);
			u16(CLASS_IN | (record.shared || legacy ? 0 : TOP_BIT));
			int ttl = legacy ? Math.min(record.ttl, 10) : record.ttl;
			u16(ttl >> 16);
			u16(ttl);
			Writer data = new Writer();
			if (record.type == SRV) {
				data.u16(0);
				data.u16(0);
				data.u16(record.port);
			}
			if (record.target != null)
				data.name(record.target);
			else
				data.out.write(record.data, 0, record.data.length);
			byte[] bytes = data.out.toByteArray();
			u16(bytes.length);
			out.write(bytes, 0, bytes.length);
		}
	}

	private static final class Reader {
		final byte[] message;
		int at;

		Reader(byte[] message) {
			this.message = message;
		}

		int u8() {
			return message[at++] & 0xff;
		}

		int u16() {
			return u8() << 8 | u8();
		}

		Name name() {
			List<String> labels = new ArrayList<>();
			int back = -1;
			for (int jumps = 0; jumps < 32 && labels.size() < 128;) {
				int length = u8();
				if (length == 0) {
					if (back >= 0)
						at = back;
					return new Name(labels.toArray(new String[0]));
				} else if (length >= 0xc0) {
					int target = (length & 0x3f) << 8 | u8();
					if (back < 0)
						back = at;
					at = target;
					jumps++;
				} else {
					labels.add(new String(message, at, length, StandardCharsets.UTF_8));
					at += length;
				}
			}
			throw new IllegalArgumentException("endless name");
		}
	}

	private static final class Question {
		Name name;
		int type;
		boolean unicast;
	}

	private void read(byte[] message, InetSocketAddress from) {
		Reader in = new Reader(message);
		int id = in.u16(), flags = in.u16(), questions = in.u16(), records = in.u16() + in.u16() + in.u16();
		List<Question> asked = new ArrayList<>();
		for (int i = 0; i < questions; i++) {
			Question question = new Question();
			question.name = in.name();
			question.type = in.u16();
			question.unicast = (in.u16() & TOP_BIT) != 0;
			asked.add(question);
		}
		if ((flags & 0x8000) == 0) {
			answer(id, asked, from);
			return;
		}
		if (from.getPort() != PORT)
			return; // RFC 6762, 6: not a multicast DNS responder
		boolean changed = false;
		for (int i = 0; i < records; i++) {
			Name name = in.name();
			int type = in.u16(), recordClass = in.u16();
			int ttl = (int)Math.min((long)in.u16() << 16 | in.u16(), 24 * 3600);
			int length = in.u16(), end = in.at + length;
			Record record = new Record(name, type, ttl);
			record.shared = (recordClass & TOP_BIT) == 0;
			if (type == PTR) {
				record.target = in.name();
			} else if (type == SRV) {
				in.at += 4;
				record.port = in.u16();
				record.target = in.name();
			} else if (type == TXT || type == A && length == 4 || type == AAAA && length == 16) {
				record.data = Arrays.copyOfRange(message, in.at, end);
			}
			in.at = end;
			if (record.target != null || record.data != null)
				changed |= learn(record);
		}
		if (changed)
			tell();
	}

	/* RFC 6762, 10: a unique record replaces the older ones of its name and type, one with a time to live of 0 is gone
	 * in a second */
	private boolean learn(Record record) {
		List<Record> records = known.get(record.name);
		if (records == null) {
			if (record.ttl == 0 || known.size() > 5000)
				return false;
			known.put(record.name, records = new ArrayList<>());
		}
		long now = SystemClock.elapsedRealtime();
		boolean changed = true;
		for (Iterator<Record> i = records.iterator(); i.hasNext();) {
			Record old = i.next();
			if (old.type != record.type)
				continue;
			if (old.sameData(record)) {
				if (record.ttl == 0) {
					old.expires = Math.min(old.expires, now + 1000);
					handler.postDelayed(expire, 1050);
					return false;
				}
				i.remove();
				changed = false;
			} else if (!record.shared && record.ttl != 0) {
				// the addresses of one message belong together, older ones are flushed
				if (now - (old.expires - old.ttl * 1000L) > 1000)
					i.remove();
			}
		}
		if (record.ttl == 0)
			return false;
		records.add(record);
		return changed;
	}

	private void expire() {
		handler.removeCallbacks(expire);
		if (socket == null)
			return;
		long now = SystemClock.elapsedRealtime();
		boolean changed = false;
		for (Iterator<List<Record>> i = known.values().iterator(); i.hasNext();) {
			List<Record> records = i.next();
			changed |= records.removeIf(record -> record.expires <= now);
			if (records.isEmpty())
				i.remove();
		}
		if (changed)
			tell();
		handler.postDelayed(expire, 30000);
	}

	private void tell() {
		for (Watcher watcher : new ArrayList<>(watchers))
			if (watchers.contains(watcher))
				watcher.changed();
	}

	/* ---- asking ---- */

	void watch(Watcher watcher) throws IOException {
		open();
		if (watchers.isEmpty() && offers.isEmpty())
			handler.postDelayed(expire, 30000);
		watchers.add(watcher);
	}

	void unwatch(Watcher watcher) {
		watchers.remove(watcher);
		closeIfUnused();
	}

	/** the known records of a name */
	List<Record> records(Name name, int type) {
		List<Record> found = new ArrayList<>();
		long now = SystemClock.elapsedRealtime();
		for (Record record : known.getOrDefault(name, Collections.emptyList()))
			if (record.type == type && record.expires > now)
				found.add(record);
		return found;
	}

	void ask(Name name, int... types) {
		if (socket == null)
			return;
		// what is known is told, so that only the others answer (RFC 6762, 7.1)
		List<Record> have = types.length == 1 && types[0] == PTR ? records(name, PTR) : Collections.emptyList();
		have = have.subList(0, Math.min(have.size(), 20));
		Writer out = new Writer();
		out.header(0, 0, types.length, have.size());
		for (int type : types) {
			out.name(name);
			out.u16(type);
			out.u16(CLASS_IN);
		}
		long now = SystemClock.elapsedRealtime();
		for (Record record : have) {
			Record told = new Record(record.name, PTR, (int)((record.expires - now) / 1000));
			told.target = record.target;
			out.record(told, false);
		}
		byte[] message = out.out.toByteArray();
		for (NetworkInterface each : interfaces)
			send(message, each, group);
	}

	/* ---- offering ---- */

	interface Offered {
		void offered(String name);
		void failed();
	}

	/** RFC 6762, 8: asks three times whether the name is taken, then tells the network */
	void offer(Offer offer, Offered listener) {
		try {
			open();
		} catch (IOException e) {
			Log.w(TAG, "no multicast DNS", e);
			listener.failed();
			return;
		}
		offers.add(offer);
		probe(offer, 0, 1, offer.name.labels[0], listener);
	}

	private void probe(Offer offer, int round, int number, String wanted, Offered listener) {
		if (!offers.contains(offer))
			return;
		boolean taken = !records(offer.name, SRV).isEmpty();
		for (Offer other : offers)
			taken |= other != offer && other.name.equals(offer.name);
		if (taken) {
			offer.name = offer.type.under(wanted + " (" + ++number + ")");
			round = 0;
		}
		if (round == 3) {
			offer.announced = true;
			listener.offered(offer.name.labels[0]);
			announce(offer, false);
			handler.postDelayed(() -> announce(offer, false), 1000);
			return;
		}
		ask(offer.name, ANY);
		final int next = round + 1, same = number;
		handler.postDelayed(() -> probe(offer, next, same, wanted, listener), 250);
	}

	void withdraw(Offer offer) {
		if (offer.announced)
			announce(offer, true);
		offers.remove(offer);
		closeIfUnused();
	}

	private void announce(Offer offer, boolean gone) {
		if (socket == null || !offers.contains(offer))
			return;
		for (NetworkInterface each : interfaces) {
			List<Record> records = recordsOf(offer, gone);
			if (!gone)
				records.addAll(addresses(each));
			send(response(0, Collections.emptyList(), records, false), each, group);
		}
	}

	private List<Record> recordsOf(Offer offer, boolean gone) {
		List<Record> records = new ArrayList<>();
		for (String subtype : offer.subtypes)
			records.add(pointer(offer.type.under("_sub").under(subtype), offer.name, gone));
		records.add(pointer(offer.type, offer.name, gone));
		if (!gone)
			records.add(pointer(Name.parse("_services._dns-sd._udp", "local"), offer.type, false));
		Record service = new Record(offer.name, SRV, gone ? 0 : TTL_HOST);
		service.port = offer.port;
		service.target = host;
		records.add(service);
		Record txt = new Record(offer.name, TXT, gone ? 0 : TTL_OTHER);
		txt.data = offer.txt;
		records.add(txt);
		return records;
	}

	private static Record pointer(Name name, Name target, boolean gone) {
		Record record = new Record(name, PTR, gone ? 0 : TTL_OTHER);
		record.target = target;
		return record;
	}

	private List<Record> addresses(NetworkInterface each) {
		List<Record> records = new ArrayList<>();
		for (InetAddress address : Collections.list(each.getInetAddresses())) {
			Record record = new Record(host, address instanceof Inet4Address ? A : AAAA, TTL_HOST);
			record.data = address.getAddress();
			records.add(record);
		}
		return records;
	}

	private static byte[] response(int id, List<Question> questions, List<Record> records, boolean legacy) {
		Writer out = new Writer();
		out.header(id, 0x8400, questions.size(), records.size());
		for (Question question : questions) {
			out.name(question.name);
			out.u16(question.type);
			out.u16(CLASS_IN);
		}
		for (Record record : records)
			out.record(record, legacy);
		return out.out.toByteArray();
	}

	private void answer(int id, List<Question> questions, InetSocketAddress from) {
		boolean legacy = from.getPort() != PORT; // a simple resolver, which wants the answer for itself (RFC 6762, 6.7)
		if (offers.isEmpty())
			return;
		NetworkInterface only = legacy ? interfaceTo(from.getAddress()) : null;
		for (NetworkInterface each : interfaces) {
			if (legacy && each != (only != null ? only : interfaces.get(0)))
				continue;
			List<Record> answers = new ArrayList<>(), more = new ArrayList<>();
			for (Offer offer : offers) {
				if (!offer.announced)
					continue;
				boolean used = false;
				for (Record record : recordsOf(offer, false)) {
					boolean wanted = false;
					for (Question question : questions)
						wanted |= question.name.equals(record.name) && (question.type == record.type || question.type == ANY);
					(wanted ? answers : more).add(record);
					used |= wanted;
				}
				if (!used)
					more.clear();
			}
			List<Record> addresses = addresses(each);
			for (Question question : questions)
				if (question.name.equals(host))
					for (Record record : addresses)
						if ((question.type == record.type || question.type == ANY) && !answers.contains(record))
							answers.add(record);
			if (answers.isEmpty())
				return;
			for (Record record : more)
				if (record.type != PTR)
					answers.add(record);
			for (Record record : addresses)
				if (!answers.contains(record))
					answers.add(record);
			send(response(legacy ? id : 0, legacy ? questions : Collections.emptyList(), answers, legacy), each, legacy ? from : group);
		}
	}

	private NetworkInterface interfaceTo(InetAddress address) {
		for (NetworkInterface each : interfaces) {
			for (java.net.InterfaceAddress own : each.getInterfaceAddresses()) {
				byte[] a = own.getAddress().getAddress(), b = address.getAddress();
				if (a.length != b.length)
					continue;
				boolean same = true;
				for (int bit = 0; bit < own.getNetworkPrefixLength(); bit++)
					same &= ((a[bit / 8] ^ b[bit / 8]) & 0x80 >> bit % 8) == 0;
				if (same)
					return each;
			}
		}
		return null;
	}

	/** the addresses of a host, IPv4 first; a link-local IPv6 address needs its interface */
	List<InetAddress> addressesOf(Name host) {
		List<InetAddress> found = new ArrayList<>();
		try {
			for (Record record : records(host, A))
				found.add(InetAddress.getByAddress(record.data));
			for (Record record : records(host, AAAA)) {
				InetAddress address = InetAddress.getByAddress(record.data);
				if (!address.isLinkLocalAddress())
					found.add(address);
				else if (!interfaces.isEmpty())
					found.add(Inet6Address.getByAddress(null, record.data, interfaces.get(0)));
			}
		} catch (IOException e) {
			Log.w(TAG, "address of " + host, e);
		}
		return found;
	}
}
