package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonInclude;

import org.jspecify.annotations.Nullable;

@JsonInclude(JsonInclude.Include.NON_NULL)
@GitHubEndpoint(
		request = "POST /orgs/{org}/actions/hosted-runners",
		unmanaged = "image_gen — a runner that builds custom images, which are content"
)
public record HostedRunnerCreateRequest(
		String name,
		Image image,
		String size,
		long runnerGroupId,
		long maximumRunners,
		@Nullable Boolean enableStaticIp
) {

	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record Image(
			String id,
			HostedRunnerImageSource source,
			@Nullable String version
	) {
	}

}
