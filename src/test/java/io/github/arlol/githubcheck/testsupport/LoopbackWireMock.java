package io.github.arlol.githubcheck.testsupport;

import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ParameterContext;

import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;

/**
 * {@code @WireMockTest}, bound to 127.0.0.1 instead of every address.
 * <p>
 * For a wildcard bind macOS picks a port another program may already hold on
 * 127.0.0.1, and that program then answers the whole test class. For a bind to
 * 127.0.0.1 it skips those ports.
 */
public class LoopbackWireMock extends WireMockExtension {

	public LoopbackWireMock() {
		super(extensionOptions().options(options()).configureStaticDsl(true));
	}

	public static WireMockConfiguration options() {
		return WireMockConfiguration.options()
				.dynamicPort()
				.bindAddress("127.0.0.1");
	}

	@Override
	public boolean supportsParameter(
			ParameterContext parameter,
			ExtensionContext context
	) {
		return parameter.getParameter().getType() == WireMockRuntimeInfo.class;
	}

	@Override
	public Object resolveParameter(
			ParameterContext parameter,
			ExtensionContext context
	) {
		return getRuntimeInfo();
	}

}
