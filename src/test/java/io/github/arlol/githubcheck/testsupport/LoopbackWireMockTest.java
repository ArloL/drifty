package io.github.arlol.githubcheck.testsupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.common.FatalStartupException;

class LoopbackWireMockTest {

	@Test
	void doesNotShareAPortWithAnotherProgramOnLoopback() throws IOException {
		try (var other = new ServerSocket(
				0,
				1,
				InetAddress.getByName("127.0.0.1")
		)) {
			var server = new WireMockServer(
					LoopbackWireMock.options().port(other.getLocalPort())
			);
			try {
				assertThatThrownBy(server::start)
						.isInstanceOf(FatalStartupException.class);
			} finally {
				server.stop();
			}
		}
	}

	@Test
	void everyTestStartsWireMockThroughIt() throws IOException {
		List<String> others = new ArrayList<>();
		int users = 0;
		try (Stream<Path> walk = Files.walk(Path.of("src/test/java"))) {
			for (Path file : walk
					.filter(path -> path.toString().endsWith("Test.java"))
					.filter(path -> !path.endsWith("LoopbackWireMockTest.java"))
					.toList()) {
				String source = Files.readString(file);
				if (source.contains("LoopbackWireMock")) {
					users++;
				} else if (source.contains("WireMockExtension")
						|| source.contains("WireMockRuntimeInfo")
						|| source.contains("WireMockServer")) {
					others.add(file.toString());
				}
				if (source.contains("junit5.WireMockTest;")
						|| source.contains("WireMockConfiguration")) {
					others.add(file.toString());
				}
			}
		}
		assertThat(users).isPositive();
		assertThat(others).isEmpty();
	}

}
