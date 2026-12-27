package io.github.arlol.githubcheck.client;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;

@GitHubEndpoint(
		response = "GET /orgs/{org}/organization-roles",
		unmanaged = { "total_count — the list says it",
				"roles.description — GitHub's words for a role of its own",
				"roles.base_role — what a role allows; the config names roles and defines none",
				"roles.permissions — likewise",
				"roles.source — a role is given the same way whoever defined it",
				"roles.organization — who defined the role, as above",
				"roles.created_at — a timestamp",
				"roles.updated_at — a timestamp" }
)
public record OrganizationRolesResponse(
		List<Role> roles
) {

	public OrganizationRolesResponse {
		roles = List.copyOf(roles);
	}

	public record Role(
			long id,
			@JsonProperty(required = true) String name
	) {
	}

}
