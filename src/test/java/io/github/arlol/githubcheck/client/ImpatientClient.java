package io.github.arlol.githubcheck.client;

import java.time.Duration;

/**
 * A client that hardly waits where GitHub names a rate limit but no time. The
 * real one waits a minute before each new attempt.
 */
public final class ImpatientClient {

	private ImpatientClient() {
	}

	public static GitHubClient at(String baseUrl) {
		return new GitHubClient(
				baseUrl,
				"test-token",
				GitHubClient.MAX_CONCURRENT_REQUESTS,
				ResponseCache.NONE,
				new RequestPacer(),
				Duration.ofMillis(100)
		);
	}

}
