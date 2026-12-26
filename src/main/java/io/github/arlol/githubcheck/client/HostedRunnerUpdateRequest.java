package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonInclude;

import org.jspecify.annotations.Nullable;

/** Null leaves a setting as it is. */
@JsonInclude(JsonInclude.Include.NON_NULL)
@GitHubEndpoint(
		request = "PATCH /orgs/{org}/actions/hosted-runners/{hosted_runner_id}",
		unmanaged = "image_gen — a runner that builds custom images, which are content"
)
public record HostedRunnerUpdateRequest(
		@Nullable String name,
		@Nullable Long runnerGroupId,
		@Nullable Long maximumRunners,
		@Nullable Boolean enableStaticIp,
		@Nullable String size,
		@Nullable String imageId,
		@Nullable HostedRunnerImageSource imageSource,
		@Nullable String imageVersion
) {
}
