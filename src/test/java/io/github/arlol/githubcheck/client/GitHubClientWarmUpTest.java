package io.github.arlol.githubcheck.client;

import static com.github.tomakehurst.wiremock.client.WireMock.head;
import static com.github.tomakehurst.wiremock.client.WireMock.headRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.io.EOFException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.channels.ClosedChannelException;
import java.nio.channels.UnresolvedAddressException;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;

/**
 * The run's first wave of requests goes out together and every one of them
 * holds a permit while the connection they share is still being opened. Traced
 * on a 101-repository account, that first wave answered in 413ms against the
 * 235ms the rest of the run saw — DNS, TCP and TLS, paid once but waited for
 * once per permit.
 */
@ExtendWith(LoopbackWireMock.class)
class GitHubClientWarmUpTest {

	@Test
	void warmUpOpensTheConnectionBeforeThereIsAnythingToSend(
			WireMockRuntimeInfo wm
	) {
		stubFor(head(urlPathEqualTo("/")).willReturn(ok()));
		GitHubClient client = new GitHubClient(wm.getHttpBaseUrl(), "t");

		client.warmUp();

		await().atMost(Duration.ofSeconds(5))
				.untilAsserted(
						() -> verify(1, headRequestedFor(urlPathEqualTo("/")))
				);
	}

	/**
	 * Nothing waits for it and nothing depends on it: the connection a run
	 * needs is opened by its first real request either way, and that request is
	 * where a host that cannot be reached has always been reported.
	 */
	@Test
	void warmUpNeverFailsTheRun() {
		GitHubClient client = new GitHubClient("http://127.0.0.1:1", "t");

		assertThatCode(client::warmUp).doesNotThrowAnyException();
	}

	@Test
	void aRequestThatCannotConnectSaysWhy() {
		GitHubClient client = new GitHubClient("http://127.0.0.1:1", "t");

		assertThatThrownBy(() -> client.getRepo("o", "r")).message()
				.isIn(
						"GET http://127.0.0.1:1/repos/o/r failed: Connection refused",
						"GET http://127.0.0.1:1/repos/o/r failed: cannot connect to 127.0.0.1"
				);
	}

	/** What Linux gives for a refused connection. */
	@Test
	void aConnectionThatFailsWithoutAReasonNamesTheHost() {
		var request = HttpRequest.newBuilder(URI.create("https://h/x")).build();
		var failure = new ConnectException();
		failure.initCause(new ClosedChannelException());

		assertThat(GitHubClient.cause(request, failure))
				.isEqualTo("cannot connect to h");
	}

	/** What the JDK throws for one: three exceptions, none with a message. */
	@Test
	void aHostThatDoesNotResolveIsNamed() {
		var request = HttpRequest.newBuilder(URI.create("https://h/x")).build();
		var failure = new ConnectException();
		failure.initCause(new UnresolvedAddressException());

		assertThat(GitHubClient.cause(request, failure))
				.isEqualTo("cannot resolve h");
	}

	@Test
	void anErrorWithoutAMessageIsNamedByItsType() {
		var request = HttpRequest.newBuilder(URI.create("http://h")).build();

		assertThat(
				GitHubClient.cause(
						request,
						new IOException(null, new EOFException(""))
				)
		).isEqualTo("IOException");
	}

}
