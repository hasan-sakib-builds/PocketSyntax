package com.pockide.environment;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;

import javax.net.ssl.SSLException;

/**
 * One chat backend. History is kept in a neutral form (Msg); each provider turns it into its own wire format and
 * parses the reply back. Two backends: OpenAI-compatible (OpenRouter, Groq, DeepSeek, ...) and Gemini native.
 */
abstract class AiProvider {
	static final class Call {
		/** Our own id, unique within the chat. */
		String id = "";
		/** Id given by the API (Gemini may send one); echoed back with the result. */
		String apiId = "";
		String name = "";
		String args = "{}";
	}

	static final class Msg {
		static final int USER = 0, MODEL = 1, TOOL = 2;
		int role;
		String text = "";
		ArrayList<Call> calls = new ArrayList<Call>();
		/** TOOL only: which call this answers. */
		String callId = "", toolName = "", apiId = "";
		/** MODEL only: provider-specific extras that must be sent back verbatim (Gemini parts with thought signatures, DeepSeek reasoning). */
		JSONArray rawParts;
		String reasoning = "";

		static Msg user(String t) {
			Msg m = new Msg();
			m.role = USER;
			m.text = t;
			return m;
		}

		static Msg model(Reply r) {
			Msg m = new Msg();
			m.role = MODEL;
			m.text = r.text;
			m.calls = r.calls;
			m.rawParts = r.rawParts;
			m.reasoning = r.reasoning;
			return m;
		}

		static Msg tool(Call c, String result) {
			Msg m = new Msg();
			m.role = TOOL;
			m.text = result;
			m.callId = c.id;
			m.toolName = c.name;
			m.apiId = c.apiId;
			return m;
		}
	}

	static final class Reply {
		String text = "";
		ArrayList<Call> calls = new ArrayList<Call>();
		JSONArray rawParts;
		String reasoning = "";
	}

	/** retry = the same request may well succeed in a few seconds (rate limit, overload). */
	static final class AiError extends Exception {
		final int code;
		final boolean retry;
		/** From the Retry-After header; 0 when unknown. */
		final long retryAfterMs;
		/** The daily quota is used up: waiting a few seconds will not help. */
		final boolean daily;

		AiError(int code, String message, boolean retry) {
			this(code, message, retry, 0, false);
		}

		AiError(int code, String message, boolean retry, long retryAfterMs, boolean daily) {
			super(message);
			this.code = code;
			this.retry = retry;
			this.retryAfterMs = retryAfterMs;
			this.daily = daily;
		}
	}

	protected final AiNet net;
	protected final String base, key, model;

	AiProvider(AiNet net, String base, String key, String model) {
		this.net = net;
		this.base = base;
		this.key = key;
		this.model = model;
	}

	abstract Reply chat(String system, ArrayList<Msg> msgs, JSONArray tools) throws Exception;

	abstract ArrayList<String> models() throws Exception;

	// ---------------------------------------------------------------- factory / helpers

	static boolean isGemini(String base) {
		String b = base == null ? "" : base.toLowerCase(Locale.ROOT);
		return b.contains("generativelanguage.googleapis.com") || b.endsWith("/v1beta") || b.contains("/v1beta/");
	}

	static String cleanBase(String b) {
		b = b == null ? "" : b.trim();
		while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
		if (isGemini(b) && b.endsWith("/openai")) b = b.substring(0, b.length() - 7);
		return b;
	}

	static AiProvider create(AiNet net, String baseUrl, String apiKey, String model) throws AiError {
		String b = cleanBase(baseUrl);
		if (b.length() == 0) throw new AiError(0, "Base URL is empty. Open AI settings and pick a provider.", false);
		String k = Agent.cleanKey(apiKey);
		String m = model == null ? "" : model.trim();
		return isGemini(b) ? new Gemini(net, b, k, m) : new OpenAi(net, b, k, m);
	}

	static LinkedHashMap<String, String> authHeaders(String base, String key) {
		LinkedHashMap<String, String> h = new LinkedHashMap<String, String>();
		h.put("Accept", "application/json");
		if (isGemini(base)) {
			if (key.length() > 0) h.put("x-goog-api-key", key);
		} else {
			if (key.length() > 0) h.put("Authorization", "Bearer " + key);
			if (base.contains("openrouter.ai")) {
				h.put("X-Title", "PocketSyntax");
				h.put("HTTP-Referer", "https://github.com/hasan-sakib-builds/PocketSyntax");
			}
		}
		return h;
	}

	protected AiNet.Resp post(String url, JSONObject body) throws Exception {
		LinkedHashMap<String, String> h = authHeaders(base, key);
		h.put("Content-Type", "application/json");
		try {
			return net.send("POST", url, h, body.toString().getBytes("UTF-8"), 180000);
		} catch (IOException e) {
			throw netError(e, url);
		} catch (SecurityException e) {
			throw permissionError();
		}
	}

	protected AiNet.Resp get(String url) throws Exception {
		try {
			return net.send("GET", url, authHeaders(base, key), null, 30000);
		} catch (IOException e) {
			throw netError(e, url);
		} catch (SecurityException e) {
			throw permissionError();
		}
	}

	static AiError permissionError() {
		return new AiError(0, "Android blocked the network call. Enable the INTERNET permission for this project in Sketchware (project settings > Permissions), then rebuild.", false);
	}

	static AiError netError(IOException e, String url) {
		String host = "";
		try {
			host = new URL(url).getHost();
		} catch (Exception ignored) {
		}
		String lead;
		if (e instanceof UnknownHostException) lead = "Can't find " + host + " (DNS lookup failed).";
		else if (e instanceof SocketTimeoutException) lead = "Timed out talking to " + host + ".";
		else if (e instanceof SSLException) lead = "Secure connection to " + host + " failed.";
		else lead = "Connection to " + host + " failed.";
		return new AiError(0, lead + "\n" + AiNet.brief(e) + "\nOpen AI settings and tap Network check to see which step breaks.", e instanceof SocketTimeoutException);
	}

	/** Error text out of a provider's JSON error body, or the first part of the raw body. */
	static String errorText(String body) {
		String t = body == null ? "" : body.trim();
		try {
			JSONObject j = null;
			if (t.startsWith("[")) j = new JSONArray(t).optJSONObject(0);
			else if (t.startsWith("{")) j = new JSONObject(t);
			if (j != null) {
				String m = errorMessage(j);
				if (m.length() > 0) return m;
			}
		} catch (JSONException ignored) {
		}
		return t.length() > 240 ? t.substring(0, 240) : t;
	}

	/** "" when the object carries no error. */
	static String errorMessage(JSONObject j) {
		Object er = j.opt("error");
		if (er == null || er == JSONObject.NULL) return "";
		if (er instanceof JSONObject) {
			JSONObject eo = (JSONObject) er;
			String m = eo.optString("message", "");
			JSONObject md = eo.optJSONObject("metadata");
			if (md != null && md.optString("raw", "").length() > 0) m += " (" + md.optString("raw") + ")";
			return m.length() > 0 ? m : eo.toString();
		}
		return String.valueOf(er);
	}

	static AiError httpError(int code, String m) {
		return httpError(code, m, 0);
	}

	/** True when a rate-limit message says the limit is per day (OpenRouter, Groq and Gemini all word it differently). */
	static boolean isDailyLimit(String low) {
		return low.contains("per day") || low.contains("perday") || low.contains("per-day") || low.contains("daily") || low.contains("(rpd)") || low.contains("(tpd)");
	}

	static AiError httpError(int code, String m, long retryAfterMs) {
		String low = m == null ? "" : m.toLowerCase(Locale.ROOT);
		if (code == 401 || (code == 400 && (low.contains("api key") || low.contains("api_key")))) {
			return new AiError(code, "The API key was rejected (HTTP " + code + "). Create a new key at the provider, paste it with no spaces and save again.\n" + m, false);
		}
		if (code == 402) return new AiError(code, "Out of credits or balance (HTTP 402). Top up at the provider, or pick a :free OpenRouter model.\n" + m, false);
		if (code == 403) return new AiError(code, "Access denied (HTTP 403). The key may lack permission for this model or region.\n" + m, false);
		if (code == 404 && low.contains("tool")) return new AiError(code, "This model does not support tool calling. Pick another model from the list.\n" + m, false);
		if (code == 404) return new AiError(code, "Model or URL not found (HTTP 404). Check the base URL and the model name.\n" + m, false);
		if (code == 429) {
			boolean daily = isDailyLimit(low);
			if (daily) return new AiError(code, "Daily limit reached (HTTP 429). It resets at midnight UTC. Add a backup provider in AI settings, or switch model.\n" + m, false, retryAfterMs, true);
			return new AiError(code, "Rate limit reached (HTTP 429). Wait a minute, or switch model.\n" + m, true, retryAfterMs, false);
		}
		if (code >= 500) return new AiError(code, "The provider had an error (HTTP " + code + "). Try again or pick another model.\n" + m, true, retryAfterMs, false);
		return new AiError(code, m + " (HTTP " + code + ")", false);
	}

	/** Parses a reply body, throwing a readable AiError for HTTP errors and error objects inside a 200. */
	protected JSONObject parse(AiNet.Resp r) throws Exception {
		String t = r.body == null ? "" : r.body.trim();
		JSONObject j = null;
		try {
			if (t.startsWith("[")) j = new JSONArray(t).optJSONObject(0);
			else if (t.startsWith("{")) j = new JSONObject(t);
		} catch (JSONException ignored) {
		}
		String err = j == null ? "" : errorMessage(j);
		if (r.code >= 400 || err.length() > 0) throw httpError(r.code, err.length() > 0 ? err : errorText(t), r.retryAfterMs);
		if (j == null) throw new AiError(r.code, "Unexpected reply (HTTP " + r.code + "): " + errorText(t), false);
		return j;
	}

	static String newCallId(int n) {
		return "call_" + n + "_" + System.nanoTime();
	}

	// ================================================================ OpenAI-compatible

	static final class OpenAi extends AiProvider {
		OpenAi(AiNet net, String base, String key, String model) {
			super(net, base, key, model);
		}

		private boolean deepSeek() {
			return base.contains("api.deepseek.com");
		}

		@Override
		Reply chat(String system, ArrayList<Msg> msgs, JSONArray tools) throws Exception {
			if (model.length() == 0) throw new AiError(0, "No model selected. Open AI settings and pick one.", false);
			JSONObject body = new JSONObject();
			body.put("model", model);
			JSONArray ms = new JSONArray();
			ms.put(new JSONObject().put("role", "system").put("content", system));
			int lastUser = -1;
			for (int i = 0; i < msgs.size(); i++) if (msgs.get(i).role == Msg.USER) lastUser = i;
			for (int i = 0; i < msgs.size(); i++) {
				Msg m = msgs.get(i);
				if (m.role == Msg.USER) {
					ms.put(new JSONObject().put("role", "user").put("content", m.text));
				} else if (m.role == Msg.MODEL) {
					JSONObject a = new JSONObject();
					a.put("role", "assistant");
					a.put("content", m.text);
					// DeepSeek wants its reasoning back only for the turn that is still running.
					if (deepSeek() && i > lastUser && m.reasoning.length() > 0) a.put("reasoning_content", m.reasoning);
					if (!m.calls.isEmpty()) {
						JSONArray tcs = new JSONArray();
						for (Call c : m.calls) {
							JSONObject fn = new JSONObject().put("name", c.name).put("arguments", c.args);
							tcs.put(new JSONObject().put("id", c.id).put("type", "function").put("function", fn));
						}
						a.put("tool_calls", tcs);
					}
					ms.put(a);
				} else {
					ms.put(new JSONObject().put("role", "tool").put("tool_call_id", m.callId).put("content", m.text));
				}
			}
			body.put("messages", ms);
			body.put("tools", tools);
			body.put("temperature", 0.2);

			JSONObject j = parse(post(base + "/chat/completions", body));
			JSONArray ch = j.optJSONArray("choices");
			JSONObject msg = ch == null || ch.length() == 0 ? null : ch.getJSONObject(0).optJSONObject("message");
			if (msg == null) throw new AiError(0, "The model returned an empty reply. Try again or pick another model.", false);
			Reply r = new Reply();
			Object content = msg.opt("content");
			if (content instanceof String) {
				r.text = (String) content;
			} else if (content instanceof JSONArray) {
				JSONArray parts = (JSONArray) content;
				StringBuilder sb = new StringBuilder();
				for (int i = 0; i < parts.length(); i++) sb.append(parts.optJSONObject(i) == null ? "" : parts.optJSONObject(i).optString("text", ""));
				r.text = sb.toString();
			}
			Object rc = msg.opt("reasoning_content");
			if (rc instanceof String) r.reasoning = (String) rc;
			JSONArray tcs = msg.optJSONArray("tool_calls");
			if (tcs != null) {
				for (int i = 0; i < tcs.length(); i++) {
					JSONObject tc = tcs.getJSONObject(i);
					JSONObject fn = tc.optJSONObject("function");
					if (fn == null) continue;
					Call c = new Call();
					c.id = tc.optString("id", "");
					if (c.id.length() == 0) c.id = newCallId(i);
					c.name = fn.optString("name", "");
					Object ar = fn.opt("arguments");
					c.args = ar instanceof String ? (String) ar : ar instanceof JSONObject ? ar.toString() : "{}";
					if (c.args.trim().length() == 0) c.args = "{}";
					r.calls.add(c);
				}
			}
			if (r.text.trim().length() == 0 && r.calls.isEmpty()) throw new AiError(0, "The model returned an empty reply. Try again or pick another model.", false);
			return r;
		}

		@Override
		ArrayList<String> models() throws Exception {
			JSONObject j = parse(get(base + "/models"));
			JSONArray data = j.optJSONArray("data");
			if (data == null) throw new AiError(0, "The provider sent no model list.", false);
			boolean or = base.contains("openrouter.ai");
			ArrayList<String> out = new ArrayList<String>();
			for (int i = 0; i < data.length(); i++) {
				JSONObject m = data.getJSONObject(i);
				String id = m.optString("id");
				if (id.length() == 0) continue;
				if (or) {
					if (!id.endsWith(":free")) continue;
					JSONArray sp = m.optJSONArray("supported_parameters");
					if (sp != null && !sp.toString().contains("\"tools\"")) continue;
				}
				if (id.startsWith("models/")) id = id.substring(7);
				out.add(id);
			}
			Collections.sort(out);
			return out;
		}
	}

	// ================================================================ Gemini native

	static final class Gemini extends AiProvider {
		Gemini(AiNet net, String base, String key, String model) {
			super(net, base, key, model);
		}

		static String modelId(String m) {
			m = m == null ? "" : m.trim();
			return m.startsWith("models/") ? m.substring(7) : m;
		}

		@Override
		Reply chat(String system, ArrayList<Msg> msgs, JSONArray tools) throws Exception {
			if (model.length() == 0) throw new AiError(0, "No model selected. Open AI settings and pick one.", false);
			JSONObject body = new JSONObject();
			body.put("systemInstruction", new JSONObject().put("parts", new JSONArray().put(new JSONObject().put("text", system))));
			JSONArray contents = new JSONArray();
			JSONArray pending = null;
			for (Msg m : msgs) {
				if (m.role == Msg.TOOL) {
					if (pending == null) pending = new JSONArray();
					JSONObject fr = new JSONObject().put("name", m.toolName).put("response", new JSONObject().put("result", m.text));
					if (m.apiId.length() > 0) fr.put("id", m.apiId);
					pending.put(new JSONObject().put("functionResponse", fr));
					continue;
				}
				if (pending != null) {
					addContent(contents, "user", pending);
					pending = null;
				}
				if (m.role == Msg.USER) {
					addContent(contents, "user", new JSONArray().put(new JSONObject().put("text", m.text)));
				} else {
					JSONArray parts = m.rawParts;
					if (parts == null) {
						parts = new JSONArray();
						if (m.text.length() > 0) parts.put(new JSONObject().put("text", m.text));
						boolean first = true;
						for (Call c : m.calls) {
							JSONObject fc = new JSONObject().put("name", c.name).put("args", parseArgs(c.args));
							if (c.apiId.length() > 0) fc.put("id", c.apiId);
							JSONObject part = new JSONObject().put("functionCall", fc);
							// This turn was written by another provider (a fallback): Gemini 3 wants a signature, this value skips the check.
							if (first) part.put("thoughtSignature", "skip_thought_signature_validator");
							first = false;
							parts.put(part);
						}
					}
					if (parts.length() > 0) addContent(contents, "model", parts);
				}
			}
			if (pending != null) addContent(contents, "user", pending);
			body.put("contents", contents);

			JSONArray decls = new JSONArray();
			for (int i = 0; i < tools.length(); i++) {
				JSONObject f = tools.getJSONObject(i).getJSONObject("function");
				JSONObject params = new JSONObject(f.getJSONObject("parameters").toString());
				upperTypes(params);
				decls.put(new JSONObject().put("name", f.optString("name")).put("description", f.optString("description")).put("parameters", params));
			}
			body.put("tools", new JSONArray().put(new JSONObject().put("functionDeclarations", decls)));
			body.put("generationConfig", new JSONObject().put("temperature", 0.2));

			JSONObject j = parse(post(base + "/models/" + modelId(model) + ":generateContent", body));
			JSONArray cands = j.optJSONArray("candidates");
			if (cands == null || cands.length() == 0) {
				JSONObject pf = j.optJSONObject("promptFeedback");
				String why = pf != null && pf.has("blockReason") ? " (blocked: " + pf.optString("blockReason") + ")" : "";
				throw new AiError(0, "Gemini returned no answer" + why + ". Try again.", false);
			}
			JSONObject cand = cands.getJSONObject(0);
			JSONObject content = cand.optJSONObject("content");
			JSONArray parts = content == null ? null : content.optJSONArray("parts");
			Reply r = new Reply();
			StringBuilder text = new StringBuilder();
			if (parts != null) {
				r.rawParts = parts;
				for (int i = 0; i < parts.length(); i++) {
					JSONObject p = parts.getJSONObject(i);
					if (p.optBoolean("thought")) continue;
					if (p.has("text")) text.append(p.optString("text"));
					JSONObject fc = p.optJSONObject("functionCall");
					if (fc != null) {
						Call c = new Call();
						c.name = fc.optString("name");
						JSONObject a = fc.optJSONObject("args");
						c.args = a == null ? "{}" : a.toString();
						c.apiId = fc.optString("id", "");
						c.id = newCallId(r.calls.size());
						r.calls.add(c);
					}
				}
			}
			r.text = text.toString();
			if (r.text.trim().length() == 0 && r.calls.isEmpty()) {
				String fr = cand.optString("finishReason", "");
				throw new AiError(0, "Gemini sent an empty answer" + (fr.length() > 0 ? " (finish reason: " + fr + ")" : "") + ". Try again or switch model.", false);
			}
			return r;
		}

		/** Consecutive turns of the same role are merged into one content block. */
		private static void addContent(JSONArray contents, String role, JSONArray parts) throws JSONException {
			int n = contents.length();
			if (n > 0 && role.equals(contents.getJSONObject(n - 1).optString("role"))) {
				JSONArray lp = contents.getJSONObject(n - 1).getJSONArray("parts");
				for (int i = 0; i < parts.length(); i++) lp.put(parts.get(i));
			} else {
				contents.put(new JSONObject().put("role", role).put("parts", parts));
			}
		}

		private static JSONObject parseArgs(String s) {
			try {
				return new JSONObject(s == null || s.trim().length() == 0 ? "{}" : s);
			} catch (JSONException e) {
				return new JSONObject();
			}
		}

		/** Gemini's schema enum is upper case: "object" becomes "OBJECT". */
		private static void upperTypes(Object o) throws JSONException {
			if (o instanceof JSONObject) {
				JSONObject j = (JSONObject) o;
				ArrayList<String> ks = new ArrayList<String>();
				Iterator<String> it = j.keys();
				while (it.hasNext()) ks.add(it.next());
				for (String k : ks) {
					Object v = j.get(k);
					if (k.equals("type") && v instanceof String) j.put(k, ((String) v).toUpperCase(Locale.ROOT));
					else upperTypes(v);
				}
			} else if (o instanceof JSONArray) {
				JSONArray a = (JSONArray) o;
				for (int i = 0; i < a.length(); i++) upperTypes(a.get(i));
			}
		}

		@Override
		ArrayList<String> models() throws Exception {
			JSONObject j = parse(get(base + "/models?pageSize=200"));
			JSONArray ms = j.optJSONArray("models");
			if (ms == null) throw new AiError(0, "Google sent no model list.", false);
			ArrayList<String> out = new ArrayList<String>();
			for (int i = 0; i < ms.length(); i++) {
				JSONObject m = ms.getJSONObject(i);
				String id = modelId(m.optString("name"));
				JSONArray sm = m.optJSONArray("supportedGenerationMethods");
				if (id.length() == 0 || sm == null || !sm.toString().contains("generateContent")) continue;
				String low = id.toLowerCase(Locale.ROOT);
				if (low.contains("tts") || low.contains("image") || low.contains("embedding") || low.contains("audio") || low.contains("live")) continue;
				out.add(id);
			}
			Collections.sort(out);
			return out;
		}
	}
}
