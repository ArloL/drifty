package io.github.arlol.githubcheck.client;

import com.fasterxml.jackson.annotation.JsonProperty;

import org.jspecify.annotations.Nullable;

/** One entry of {@code GET /orgs/{org}/actions/hosted-runners}. */
@GitHubEndpoint(
		response = { "POST /orgs/{org}/actions/hosted-runners",
				"PATCH /orgs/{org}/actions/hosted-runners/{hosted_runner_id}" },
		unmanaged = { "platform — follows from the image",
				"public_ips — GitHub picks the addresses",
				"last_active_on — says when it was used, which is not a setting",
				"image_gen — a runner that builds custom images, which are content",
				"image_details.size_gb — follows from the image",
				"image_details.display_name — follows from the image",
				"machine_size_details.cpu_cores — follows from the size",
				"machine_size_details.memory_gb — follows from the size",
				"machine_size_details.storage_gb — follows from the size" }
)
public record HostedRunnerResponse(
		long id,
		@JsonProperty(required = true) String name,
		@Nullable Long runnerGroupId,
		@Nullable ImageDetails imageDetails,
		@JsonProperty(required = true) MachineSizeDetails machineSizeDetails,
		@JsonProperty(required = true) String status,
		@Nullable Long maximumRunners,
		boolean publicIpEnabled
) {

	public record ImageDetails(
			@JsonProperty(required = true) String id,
			@JsonProperty(required = true) String source,
			@Nullable String version
	) {
	}

	/** One of those a runner group lists, larger or self-hosted. */
	public record Named(
			@JsonProperty(required = true) String name
	) {
	}

	public record MachineSizeDetails(
			@JsonProperty(required = true) String id
	) {
	}

}
