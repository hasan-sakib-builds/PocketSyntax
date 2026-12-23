package com.pockide.environment;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

/**
 * The providers the agent may use, in order: the main one first, then the backups from AI settings.
 * When one fails (rate limit, quota, outage, bad key) the agent moves on to the next instead of giving up,
 * and a provider that just failed is left alone for a while so the next task does not waste a request on it
 * (OpenRouter counts failed requests against the daily limit).
 */
final class AiChain {

	static final class Profile {
		final String base, key, model;

		Profile(String base, String key, String model) {
			this.base = base == null ? "" : base.trim();
			this.key = key == null ? "" : key.trim();
			this.model = model == null ? "" : model.trim();
		}

		String id() {
			return base.toLowerCase(Locale.ROOT) + "|" + model;
		}

		/** "openrouter.ai / qwen3-coder:free" */
		String label() {
			String h = VPrefs.hostOf(base);
			return h + (model.length() > 0 ? " / " + model : "");
		}

		boolean isFreeModel() {
			return model.toLowerCase(Locale.ROOT).endsWith(":free");
		}
	}

	private static final HashMap<String, Long> BLOCKED = new HashMap<String, Long>();

	private final ArrayList<Profile> profiles = new ArrayList<Profile>();
	private final AiProvider[] providers;
	private int cur;

	AiChain(List<Profile> list, long now) {
		profiles.addAll(list);
		providers = new AiProvider[profiles.size()];
		// start at the first provider that is not cooling down; if all are, start at the main one
		cur = 0;
		for (int i = 0; i < profiles.size(); i++) {
			if (!isBlocked(profiles.get(i), now)) {
				cur = i;
				break;
			}
		}
	}

	int size() {
		return profiles.size();
	}

	Profile current() {
		return profiles.get(cur);
	}

	/** Provider object for the current profile; may throw AiError (for example an empty base URL). */
	AiProvider provider(AiNet net) throws AiProvider.AiError {
		if (providers[cur] == null) {
			Profile p = profiles.get(cur);
			providers[cur] = AiProvider.create(net, p.base, p.key, p.model);
		}
		return providers[cur];
	}

	/** Moves to the next usable provider. False when there is none left. */
	boolean next(long now) {
		for (int i = cur + 1; i < profiles.size(); i++) {
			if (!isBlocked(profiles.get(i), now)) {
				cur = i;
				return true;
			}
		}
		return false;
	}

	String triedList() {
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i <= cur && i < profiles.size(); i++) {
			if (sb.length() > 0) sb.append(", ");
			sb.append(profiles.get(i).label());
		}
		return sb.toString();
	}

	// ------------------------------------------------------------------ retry rules

	/** Milliseconds to wait before asking the same provider again, or -1 when it is better to move on. */
	static long waitFor(AiProvider.AiError e, int attempt) {
		if (!e.retry || e.daily || attempt >= 2) return -1;
		long w = e.retryAfterMs > 0 ? e.retryAfterMs : (attempt == 0 ? 3000 : 8000);
		return w > 20000 ? -1 : w;
	}

	/** How long a provider should be left alone after this error. */
	static long coolDownMs(AiProvider.AiError e, long now) {
		if (e.daily) return Math.max(60000, nextUtcMidnight(now) - now);
		if (e.retryAfterMs > 0) return Math.min(e.retryAfterMs, 10 * 60000L);
		if (e.code == 429) return 60000;
		if (e.code == 401 || e.code == 402 || e.code == 403 || e.code == 404) return 10 * 60000L;
		return 2 * 60000L;
	}

	static long nextUtcMidnight(long now) {
		long day = 24L * 60 * 60 * 1000;
		return (now / day + 1) * day;
	}

	static synchronized void block(Profile p, AiProvider.AiError e, long now) {
		BLOCKED.put(p.id(), now + coolDownMs(e, now));
	}

	static synchronized boolean isBlocked(Profile p, long now) {
		Long until = BLOCKED.get(p.id());
		if (until == null) return false;
		if (until <= now) {
			BLOCKED.remove(p.id());
			return false;
		}
		return true;
	}

	static synchronized void clearBlocks() {
		BLOCKED.clear();
	}
}
