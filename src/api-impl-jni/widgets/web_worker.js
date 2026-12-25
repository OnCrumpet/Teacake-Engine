/* Runs in the pages whose document the app answered (WebViewClient.shouldInterceptRequest()), before their own scripts,
 * and in their workers; see frame_scripts_reply() in android_webkit_WebView.c. In a worker, base is its script's URL.
 *
 * WebKit takes the URL of a worker's response for the worker's own, which is an atl-intercept: one when the app
 * answered. The worker then has an origin that is not its page's: it finds none of the page's data, and WebKit ends the
 * page's process when it asks for a lock (Logseq). So a worker of the page's origin starts as a blob, which has the
 * page's origin, takes the script's URL for its location and loads the script. */
(function install(base) {
	var scope = self, Native = scope.Worker;
	function absolute(url) {
		try { return typeof url === "string" || url instanceof URL ? new URL(url, base).href : url; } catch (e) { return url; }
	}
	function blob(source) {
		var url = URL.createObjectURL(new Blob([source], {type: "text/javascript"}));
		setTimeout(function() { URL.revokeObjectURL(url); }, 60000);
		return url;
	}
	if (Native) {
		var origin = base ? new URL(base).origin : location.origin;
		scope.Worker = new Proxy(Native, {construct: function(target, args, newTarget) {
			var url = null;
			try { url = new URL(args[0], base || document.baseURI); } catch (e) {}
			if (url && url.origin === origin && /^https?:$/.test(url.protocol)) {
				var href = JSON.stringify(url.href), prelude = "(" + install + ")(" + href + ");";
				args = Array.prototype.slice.call(args);
				if (args[1] && args[1].type === "module")
					args[0] = blob("import " + JSON.stringify(blob(prelude)) + "; import " + href + ";");
				else
					args[0] = blob(prelude + "importScripts(" + href + ");");
			}
			return Reflect.construct(target, args, newTarget);
		}});
	}
	if (!base)
		return;
	var url = new URL(base), place = {toString: {value: function() { return url.href; }}};
	["href", "origin", "protocol", "host", "hostname", "port", "pathname", "search", "hash"].forEach(function(name) {
		place[name] = {value: url[name], enumerable: true};
	});
	Object.defineProperty(scope, "location", {value: Object.create(WorkerLocation.prototype, place), configurable: true, enumerable: true});
	var importScripts = scope.importScripts, fetch = scope.fetch, open = XMLHttpRequest.prototype.open;
	scope.importScripts = function() { return importScripts.apply(scope, Array.prototype.map.call(arguments, absolute)); };
	scope.fetch = function(resource, options) { return fetch.call(scope, absolute(resource), options); };
	XMLHttpRequest.prototype.open = function(method, url) {
		var args = Array.prototype.slice.call(arguments);
		args[1] = absolute(url);
		return open.apply(this, args);
	};
	["Request", "EventSource"].forEach(function(name) {
		if (scope[name])
			scope[name] = new Proxy(scope[name], {construct: function(target, args, newTarget) {
				return Reflect.construct(target, [absolute(args[0])].concat(Array.prototype.slice.call(args, 1)), newTarget);
			}});
	});

	/* FileSystemFileHandle.createSyncAccessHandle(): WebKitGTK (2.54) refuses it ("Backend does not support this
	 * operation") and leaves the file locked, and SQLite's databases in the browser need it. Here the file is kept in
	 * memory; flush(), close() and the end of the script that wrote take the changed blocks to the app process, which
	 * writes them into WebKit's file (private_file_request() there). A file in the origin's private file system with a
	 * name nobody can guess shows the app process which origin's files these are. */
	if (!scope.FileSystemFileHandle || !scope.isSecureContext)
		return;
	var BLOCK = 4096, token = null;
	function send(operation, path, body) {
		var request = new XMLHttpRequest();
		open.call(request, "POST", "atl-intercept://atl-files/" + operation + path, false);
		request.responseType = "arraybuffer";
		try { request.send(body); } catch (e) {}
		if (request.status !== 200)
			throw new DOMException("The file cannot be " + (operation === "read" ? "read" : "written"), "InvalidStateError");
		return request.response;
	}
	function getToken(root) {
		if (!token) {
			var name = ".atl-" + Array.from(crypto.getRandomValues(new Uint8Array(24)), function(b) { return (b + 256).toString(16).slice(1); }).join("");
			token = root.getFileHandle(name, {create: true}).then(function() {
				try { send("find", "/" + name); } finally { root.removeEntry(name).catch(function() {}); }
				return name;
			});
			token.catch(function() { token = null; });
		}
		return token;
	}
	function accessHandle(path, release) {
		var data = new Uint8Array(send("read", path)), size = data.length, smallest = size, saved = size;
		var cursor = 0, changed = new Set(), timer = 0, closed = false;
		function check() {
			if (closed)
				throw new DOMException("The access handle is closed", "InvalidStateError");
		}
		function reserve(length) {
			if (length <= data.length)
				return;
			var larger = new Uint8Array(Math.max(length, data.length * 2, BLOCK));
			larger.set(data.subarray(0, size));
			data = larger;
		}
		function save() {
			clearTimeout(timer);
			timer = 0;
			if (!changed.size && smallest === saved && size === saved)
				return;
			var blocks = Array.from(changed).sort(function(a, b) { return a - b; }), ranges = [], total = 16;
			for (var i = 0; i < blocks.length; i++) {
				var start = blocks[i] * BLOCK, end = Math.min(start + BLOCK, size), last = ranges[ranges.length - 1];
				if (start >= size)
					break;
				if (last && last[1] === start) {
					last[1] = end;
				} else {
					ranges.push([start, end]);
					total += 16;
				}
				total += end - start;
			}
			var body = new Uint8Array(total), view = new DataView(body.buffer), offset = 16;
			view.setBigUint64(0, BigInt(smallest), true);
			view.setBigUint64(8, BigInt(size), true);
			ranges.forEach(function(range) {
				view.setBigUint64(offset, BigInt(range[0]), true);
				view.setBigUint64(offset + 8, BigInt(range[1] - range[0]), true);
				body.set(data.subarray(range[0], range[1]), offset + 16);
				offset += 16 + range[1] - range[0];
			});
			send("write", path, body);
			changed.clear();
			smallest = saved = size;
		}
		function saveSoon() {
			if (!timer)
				timer = setTimeout(save, 0);
		}
		function bytes(buffer) {
			return ArrayBuffer.isView(buffer) ? new Uint8Array(buffer.buffer, buffer.byteOffset, buffer.byteLength) : new Uint8Array(buffer);
		}
		function position(options) {
			return options && options.at !== undefined ? Number(options.at) : cursor;
		}
		var methods = {
			read: function(buffer, options) {
				check();
				var to = bytes(buffer), at = Math.min(position(options), size), part = data.subarray(at, Math.min(at + to.length, size));
				to.set(part);
				cursor = at + part.length;
				return part.length;
			},
			write: function(buffer, options) {
				check();
				var from = bytes(buffer), at = position(options), end = at + from.length;
				if (!from.length)
					return 0;
				reserve(end);
				if (at > size)
					data.fill(0, size, at);
				data.set(from, at);
				// what lies between the old end and this is new as well
				for (var block = Math.floor(Math.min(at, size) / BLOCK); block * BLOCK < end; block++)
					changed.add(block);
				size = Math.max(size, end);
				cursor = end;
				saveSoon();
				return from.length;
			},
			truncate: function(length) {
				check();
				length = Number(length);
				reserve(length);
				if (length > size)
					data.fill(0, size, length);
				size = length;
				smallest = Math.min(smallest, size);
				cursor = Math.min(cursor, size);
				saveSoon();
			},
			getSize: function() {
				check();
				return size;
			},
			flush: function() {
				check();
				save();
			},
			close: function() {
				if (closed)
					return;
				try { save(); } finally {
					closed = true;
					data = null;
					release();
				}
			},
		};
		var handle = Object.create(scope.FileSystemSyncAccessHandle ? FileSystemSyncAccessHandle.prototype : Object.prototype);
		Object.keys(methods).forEach(function(name) { Object.defineProperty(handle, name, {value: methods[name], configurable: true, writable: true}); });
		return handle;
	}
	FileSystemFileHandle.prototype.createSyncAccessHandle = function() {
		var file = this;
		return navigator.storage.getDirectory().then(function(root) {
			return Promise.all([root.resolve(file), getToken(root)]);
		}).then(function(found) {
			if (!found[0])
				throw new DOMException("The file is not in the private file system", "InvalidStateError");
			var path = "/" + found[1] + "/" + found[0].map(encodeURIComponent).join("/");
			// one handle for a file at a time, also among workers; the lock goes with the worker
			return new Promise(function(resolve, reject) {
				navigator.locks.request("atl-file:" + found[0].join("/"), {ifAvailable: true}, function(lock) {
					if (!lock)
						throw new DOMException("The file is in use", "NoModificationAllowedError");
					return new Promise(function(release) { resolve(accessHandle(path, release)); });
				}).catch(reject);
			});
		});
	};
})()
