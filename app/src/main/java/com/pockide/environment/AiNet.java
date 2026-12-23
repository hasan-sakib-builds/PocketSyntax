package com.pockide.environment;

import android.content.Context;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Build;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * All network access of the AI assistant lives here.
 * Route 1 is a normal HttpURLConnection (system DNS). If that fails at connection level (DNS filtered, TCP reset, TLS
 * failure) the same request is repeated over "secure DNS": the host is resolved through DNS-over-HTTPS (1.1.1.1 / 8.8.8.8)
 * and a hand-made HTTPS/1.1 request goes to the returned IP with the correct SNI and certificate check.
 * diagnose() runs every step one by one so a failure can be pinned to permission, DNS, TCP, TLS or the API key.
 */
final class AiNet {
	static final class Resp {
		final int code;
		final String body;
		final String route;
		/** From the Retry-After header; 0 when the server did not say. */
		final long retryAfterMs;

		Resp(int code, String body, String route) {
			this(code, body, route, 0);
		}

		Resp(int code, String body, String route, long retryAfterMs) {
			this.code = code;
			this.body = body;
			this.route = route;
			this.retryAfterMs = retryAfterMs;
		}
	}

	private static final Pattern IPV4 = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");

	private volatile HttpURLConnection conn;
	private volatile Socket sock;
	private volatile boolean aborted;

	void reset() {
		aborted = false;
	}

	/** Safe to call from any thread: breaks a request that is waiting on the network. */
	void abort() {
		aborted = true;
		HttpURLConnection c = conn;
		if (c != null) {
			try {
				c.disconnect();
			} catch (Exception ignored) {
			}
		}
		Socket s = sock;
		if (s != null) {
			try {
				s.close();
			} catch (Exception ignored) {
			}
		}
	}

	Resp send(String method, String url, Map<String, String> headers, byte[] body, int readMs) throws IOException {
		if (aborted) throw new IOException("Stopped.");
		try {
			return viaSystem(method, url, headers, body, readMs);
		} catch (IOException first) {
			if (aborted || !worthFallback(first) || !url.startsWith("https://")) throw first;
			try {
				return viaDoh(method, url, headers, body, readMs);
			} catch (IOException second) {
				if (aborted) throw second;
				throw new IOException(brief(first) + "  |  secure-DNS route: " + brief(second), first);
			}
		}
	}

	private static boolean worthFallback(IOException e) {
		if (e instanceof UnknownHostException || e instanceof SSLException || e instanceof SocketException) return true;
		return e instanceof SocketTimeoutException && String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT).contains("connect");
	}

	static String brief(Throwable e) {
		String m = e.getMessage();
		return e.getClass().getSimpleName() + (m == null || m.length() == 0 ? "" : ": " + m);
	}

	// ---------------------------------------------------------------- route 1: system

	private Resp viaSystem(String method, String url, Map<String, String> headers, byte[] body, int readMs) throws IOException {
		HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
		conn = c;
		try {
			c.setConnectTimeout(15000);
			c.setReadTimeout(readMs);
			c.setUseCaches(false);
			c.setRequestMethod(method);
			if (headers != null) {
				for (Map.Entry<String, String> e : headers.entrySet()) c.setRequestProperty(e.getKey(), e.getValue());
			}
			if (body != null) {
				c.setDoOutput(true);
				c.setFixedLengthStreamingMode(body.length);
				OutputStream os = c.getOutputStream();
				os.write(body);
				os.close();
			}
			int code = c.getResponseCode();
			String txt = readAll(code >= 400 ? c.getErrorStream() : c.getInputStream());
			return new Resp(code, txt, "system DNS", retryAfter(c.getHeaderField("Retry-After")));
		} finally {
			conn = null;
			c.disconnect();
		}
	}

	/** Retry-After as milliseconds (the seconds form only); 0 when missing or not a number. */
	static long retryAfter(String v) {
		if (v == null) return 0;
		try {
			double sec = Double.parseDouble(v.trim());
			return sec > 0 && sec < 86400 ? (long) (sec * 1000) : 0;
		} catch (NumberFormatException e) {
			return 0;
		}
	}

	static String readAll(InputStream is) throws IOException {
		if (is == null) return "";
		try {
			ByteArrayOutputStream bo = new ByteArrayOutputStream();
			byte[] buf = new byte[8192];
			int n;
			while ((n = is.read(buf)) > 0 && bo.size() < 4000000) bo.write(buf, 0, n);
			return new String(bo.toByteArray(), "UTF-8");
		} finally {
			try {
				is.close();
			} catch (IOException ignored) {
			}
		}
	}

	// ---------------------------------------------------------------- route 2: secure DNS + raw HTTPS

	private Resp viaDoh(String method, String url, Map<String, String> headers, byte[] body, int readMs) throws IOException {
		URL u = new URL(url);
		String host = u.getHost();
		int port = u.getPort() > 0 ? u.getPort() : 443;
		String path = u.getFile();
		if (path == null || path.length() == 0) path = "/";
		ArrayList<String> ips = resolveDoh(host);
		if (ips.isEmpty()) throw new IOException("secure DNS (1.1.1.1 / 8.8.8.8) gave no address for " + host);
		IOException last = new IOException("no address");
		for (String ip : ips) {
			if (aborted) throw new IOException("Stopped.");
			try {
				return rawHttps(ip, host, port, path, method, headers, body, readMs);
			} catch (IOException e) {
				last = e;
			}
		}
		throw last;
	}

	/** IPv4 addresses of host via DNS-over-HTTPS (JSON API). Empty when both resolvers are unreachable. */
	static ArrayList<String> resolveDoh(String host) {
		String[] endpoints = {"https://1.1.1.1/dns-query?type=A&name=", "https://8.8.8.8/resolve?type=A&name="};
		for (String ep : endpoints) {
			HttpURLConnection c = null;
			try {
				c = (HttpURLConnection) new URL(ep + host).openConnection();
				c.setConnectTimeout(6000);
				c.setReadTimeout(6000);
				c.setRequestProperty("Accept", "application/dns-json");
				if (c.getResponseCode() != 200) continue;
				JSONObject j = new JSONObject(readAll(c.getInputStream()));
				JSONArray an = j.optJSONArray("Answer");
				ArrayList<String> out = new ArrayList<String>();
				if (an != null) {
					for (int i = 0; i < an.length() && out.size() < 4; i++) {
						JSONObject a = an.getJSONObject(i);
						String d = a.optString("data");
						if (a.optInt("type") == 1 && IPV4.matcher(d).matches()) out.add(d);
					}
				}
				if (!out.isEmpty()) return out;
			} catch (Exception ignored) {
			} finally {
				if (c != null) c.disconnect();
			}
		}
		return new ArrayList<String>();
	}

	private Resp rawHttps(String ip, String host, int port, String path, String method, Map<String, String> headers, byte[] body, int readMs)
			throws IOException {
		Socket raw = new Socket();
		sock = raw;
		SSLSocket ssl = null;
		try {
			raw.connect(new InetSocketAddress(InetAddress.getByName(ip), port), 12000);
			raw.setSoTimeout(readMs);
			ssl = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault()).createSocket(raw, host, port, true);
			sock = ssl;
			ssl.startHandshake();
			if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, ssl.getSession())) {
				throw new SSLException("certificate does not match " + host);
			}
			StringBuilder rq = new StringBuilder();
			rq.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
			rq.append("Host: ").append(host).append("\r\n");
			rq.append("Connection: close\r\nAccept-Encoding: identity\r\n");
			if (headers != null) {
				for (Map.Entry<String, String> e : headers.entrySet()) rq.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
			}
			if (body != null) rq.append("Content-Length: ").append(body.length).append("\r\n");
			rq.append("\r\n");
			OutputStream os = ssl.getOutputStream();
			os.write(rq.toString().getBytes("UTF-8"));
			if (body != null) os.write(body);
			os.flush();

			InputStream in = new BufferedInputStream(ssl.getInputStream(), 8192);
			String status = readLine(in);
			if (status == null || !status.startsWith("HTTP/")) throw new IOException("bad HTTP reply: " + status);
			int code;
			boolean chunked = false;
			long clen = -1;
			long retryMs = 0;
			ByteArrayOutputStream bo = new ByteArrayOutputStream();
			try {
				String[] sp = status.split(" ");
				code = Integer.parseInt(sp[1].trim());
				String line;
				while ((line = readLine(in)) != null && line.length() > 0) {
					int ci = line.indexOf(':');
					if (ci < 0) continue;
					String k = line.substring(0, ci).trim().toLowerCase(Locale.ROOT);
					String v = line.substring(ci + 1).trim();
					if (k.equals("transfer-encoding") && v.toLowerCase(Locale.ROOT).contains("chunked")) chunked = true;
					else if (k.equals("content-length")) clen = Long.parseLong(v);
					else if (k.equals("retry-after")) retryMs = retryAfter(v);
				}
				if (chunked) {
					while (bo.size() < 4000000) {
						String sz = readLine(in);
						if (sz == null) break;
						int sc = sz.indexOf(';');
						if (sc >= 0) sz = sz.substring(0, sc);
						sz = sz.trim();
						if (sz.length() == 0) continue;
						int n = Integer.parseInt(sz, 16);
						if (n == 0) break;
						copy(in, bo, n);
						readLine(in);
					}
				} else if (clen >= 0) {
					copy(in, bo, clen);
				} else {
					byte[] buf = new byte[8192];
					int n;
					while ((n = in.read(buf)) > 0 && bo.size() < 4000000) bo.write(buf, 0, n);
				}
			} catch (NumberFormatException | ArrayIndexOutOfBoundsException e) {
				throw new IOException("bad HTTP framing");
			}
			return new Resp(code, new String(bo.toByteArray(), "UTF-8"), "secure DNS " + ip, retryMs);
		} finally {
			sock = null;
			try {
				if (ssl != null) ssl.close();
				else raw.close();
			} catch (IOException ignored) {
			}
		}
	}

	private static void copy(InputStream in, ByteArrayOutputStream out, long n) throws IOException {
		byte[] buf = new byte[8192];
		while (n > 0) {
			int r = in.read(buf, 0, (int) Math.min(buf.length, n));
			if (r < 0) break;
			out.write(buf, 0, r);
			n -= r;
		}
	}

	private static String readLine(InputStream in) throws IOException {
		StringBuilder sb = new StringBuilder();
		int b;
		while ((b = in.read()) != -1) {
			if (b == '\n') break;
			if (b != '\r' && sb.length() < 16384) sb.append((char) b);
		}
		if (b == -1 && sb.length() == 0) return null;
		return sb.toString();
	}

	// ---------------------------------------------------------------- diagnostics

	/** Step-by-step connectivity report for the settings screen. Runs network I/O: call from a background thread. */
	static String diagnose(Context ctx, String baseUrl, String key, String model) {
		StringBuilder o = new StringBuilder();
		String base = AiProvider.cleanBase(baseUrl);
		key = Agent.cleanKey(key);
		String host;
		try {
			host = new URL(base).getHost();
		} catch (Exception e) {
			return "✗ Base URL is not a valid URL:\n" + baseUrl;
		}
		if (host == null || host.length() == 0) return "✗ Base URL has no host name:\n" + baseUrl;
		boolean gem = AiProvider.isGemini(base);

		boolean perm = ctx.getPackageManager().checkPermission("android.permission.INTERNET", ctx.getPackageName()) == PackageManager.PERMISSION_GRANTED;
		o.append(perm ? "✓ " : "✗ ").append("INTERNET permission: ")
				.append(perm ? "granted" : "MISSING. Enable it in Sketchware (project settings > Permissions) and rebuild.").append('\n');
		o.append("• Network: ").append(netInfo(ctx)).append('\n');
		o.append("• Provider: ").append(gem ? "Gemini (native API)" : "OpenAI-compatible").append(" @ ").append(host).append('\n');
		if (key.length() == 0) o.append("✗ API key is empty\n");
		else o.append("✓ API key present (").append(key.length()).append(" chars, starts with \"").append(key.substring(0, Math.min(3, key.length()))).append("\")\n");

		String sysIp = null;
		long t0 = System.currentTimeMillis();
		try {
			InetAddress[] all = InetAddress.getAllByName(host);
			StringBuilder ips = new StringBuilder();
			for (int i = 0; i < all.length && i < 3; i++) {
				if (i > 0) ips.append(", ");
				ips.append(all[i].getHostAddress());
				if (sysIp == null && IPV4.matcher(all[i].getHostAddress()).matches()) sysIp = all[i].getHostAddress();
			}
			if (sysIp == null) sysIp = all[0].getHostAddress();
			o.append("✓ System DNS: ").append(ips).append(" (").append(System.currentTimeMillis() - t0).append(" ms)\n");
		} catch (Exception e) {
			o.append("✗ System DNS failed: ").append(brief(e)).append('\n');
		}

		ArrayList<String> doh = resolveDoh(host);
		if (doh.isEmpty()) o.append("✗ Secure DNS (1.1.1.1 / 8.8.8.8): no answer\n");
		else o.append("✓ Secure DNS: ").append(doh.get(0)).append(doh.size() > 1 ? " (+" + (doh.size() - 1) + " more)" : "").append('\n');

		boolean tcpOk = false;
		String[] targets = {sysIp, doh.isEmpty() ? null : doh.get(0)};
		String[] labels = {"system IP", "secure-DNS IP"};
		for (int i = 0; i < 2; i++) {
			if (targets[i] == null || (i == 1 && targets[1].equals(targets[0]))) continue;
			Socket s = new Socket();
			long t1 = System.currentTimeMillis();
			try {
				s.connect(new InetSocketAddress(InetAddress.getByName(targets[i]), 443), 8000);
				tcpOk = true;
				o.append("✓ TCP 443 to ").append(labels[i]).append(' ').append(targets[i]).append(" (").append(System.currentTimeMillis() - t1).append(" ms)\n");
			} catch (Exception e) {
				o.append("✗ TCP 443 to ").append(labels[i]).append(' ').append(targets[i]).append(": ").append(brief(e)).append('\n');
			} finally {
				try {
					s.close();
				} catch (IOException ignored) {
				}
			}
		}
		if (targets[0] == null && targets[1] == null) o.append("✗ TCP 443: no address to try\n");

		boolean ok = false;
		String url = gem ? base + "/models?pageSize=1" : base.contains("openrouter") ? base + "/auth/key" : base + "/models";
		try {
			Resp r = new AiNet().send("GET", url, AiProvider.authHeaders(base, key), null, 20000);
			if (r.code == 200) {
				ok = true;
				o.append("✓ HTTPS + API key: HTTP 200 via ").append(r.route).append('\n');
			} else {
				o.append("✗ Server reached via ").append(r.route).append(", but ").append(AiProvider.httpError(r.code, AiProvider.errorText(r.body)).getMessage()).append('\n');
			}
			if (ok && base.contains("api.deepseek.com")) o.append(deepSeekBalance(key));
			if (ok && gem && model != null && model.trim().length() > 0) {
				String mid = AiProvider.Gemini.modelId(model);
				Resp m = new AiNet().send("GET", base + "/models/" + mid, AiProvider.authHeaders(base, key), null, 20000);
				o.append(m.code == 200 ? "✓ Model " + mid + ": available\n" : "✗ Model " + mid + ": HTTP " + m.code + " (" + AiProvider.errorText(m.body) + ")\n");
			}
		} catch (SecurityException e) {
			o.append("✗ Android blocked the network call (permission).\n");
		} catch (IOException e) {
			o.append("✗ HTTPS request failed: ").append(brief(e)).append('\n');
		}

		o.append('\n');
		if (ok) o.append("RESULT: ready. You can chat now.");
		else if (!perm) o.append("RESULT: fix the INTERNET permission first, then rebuild.");
		else if (key.length() == 0) o.append("RESULT: paste your API key.");
		else if (doh.isEmpty() && sysIp == null) o.append("RESULT: DNS is blocked on this network. Try Wi-Fi instead of mobile data (or the reverse), or a VPN.");
		else if (!tcpOk) o.append("RESULT: port 443 to this provider is blocked by your network. Try another network or a VPN.");
		else o.append("RESULT: the network works but the API refused the request. Read the line marked ✗ above.");
		return o.toString();
	}

	/** DeepSeek keys stay valid with an empty wallet; say so before chat calls start failing with HTTP 402. */
	private static String deepSeekBalance(String key) {
		try {
			Resp r = new AiNet().send("GET", "https://api.deepseek.com/user/balance", AiProvider.authHeaders("https://api.deepseek.com", key), null, 15000);
			if (r.code != 200) return "";
			JSONObject j = new JSONObject(r.body);
			JSONArray bi = j.optJSONArray("balance_infos");
			if (bi == null || bi.length() == 0) return "";
			JSONObject b0 = bi.getJSONObject(0);
			String amt = b0.optString("total_balance", "?");
			double v;
			try {
				v = Double.parseDouble(amt);
			} catch (NumberFormatException e) {
				v = 1;
			}
			boolean empty = !j.optBoolean("is_available", true) || v <= 0;
			return (empty ? "✗ " : "✓ ") + "DeepSeek balance: " + amt + " " + b0.optString("currency", "") + (empty ? " (empty: add credit or chat fails with HTTP 402)" : "") + "\n";
		} catch (Exception e) {
			return "";
		}
	}

	private static String netInfo(Context ctx) {
		StringBuilder sb = new StringBuilder();
		try {
			if (Build.VERSION.SDK_INT >= 23) {
				ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
				Network n = cm.getActiveNetwork();
				if (n == null) {
					sb.append("no active network");
				} else {
					NetworkCapabilities nc = cm.getNetworkCapabilities(n);
					if (nc != null) {
						sb.append(nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? "Wi-Fi" : nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ? "mobile data" : "other");
						if (nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) sb.append(" + VPN");
						sb.append(nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ? ", validated" : ", NOT validated");
					}
				}
			}
		} catch (Throwable t) {
			sb.append("unknown");
		}
		try {
			String mode = Settings.Global.getString(ctx.getContentResolver(), "private_dns_mode");
			sb.append("; Private DNS: ").append(mode == null ? "default" : mode);
		} catch (Throwable ignored) {
		}
		return sb.toString();
	}
}
