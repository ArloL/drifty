package io.github.arlol.githubcheck;

import org.jspecify.annotations.Nullable;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;

import io.github.arlol.githubcheck.client.AccountPlan;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.OrganizationResponse;
import io.github.arlol.githubcheck.client.RepoRef;

/**
 * Which accounts a run reads are on GitHub Free, asked once per account and
 * only by the repository that needs it.
 * <p>
 * There a private repository can have no wiki, auto-merge, ruleset or classic
 * branch protection, and no repository response says so. GitHub names an
 * organization's plan in {@code GET /orgs/{org}}, but only to its owners, and a
 * user's in {@code GET /user}, but only to a token with a scope drifty does not
 * ask for. What it tells every token is the refusal to list a private
 * repository's rulesets, so that is read wherever no plan is named. When that
 * fails too nothing is unavailable, and every setting is compared.
 * <p>
 * Every repository of an account shares one read, and the first repository that
 * asks sends it.
 */
final class AccountPlans {

	private final GitHubClient client;
	private final Map<String, FutureTask<Boolean>> free = new ConcurrentHashMap<>();

	AccountPlans(GitHubClient client) {
		this.client = client;
	}

	/**
	 * Why {@code ref}, a private repository, cannot have what takes a paid
	 * plan, or {@code null} when it can or nothing says otherwise.
	 */
	@Nullable
	String unavailable(RepoRef ref, boolean organizationOwned) {
		return isFree(
				ref,
				organizationOwned
		) ? "GitHub offers this on a private repository only with a paid plan, and " + ref.owner() + " is on GitHub Free" : null;
	}

	/** Whichever repository asks first reads it; the rest wait for that. */
	private boolean isFree(RepoRef ref, boolean organizationOwned) {
		var task = new FutureTask<>(
				() -> (organizationOwned ? organizationPlan(ref.owner())
						: Optional.<String>empty())
						.map("free"::equalsIgnoreCase)
						.orElseGet(() -> refusesRulesets(ref))
		);
		var existing = free
				.putIfAbsent(ref.owner().toLowerCase(Locale.ROOT), task);
		if (existing == null) {
			task.run();
			existing = task;
		}
		try {
			return existing.get();
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return false;
		} catch (ExecutionException e) {
			return false;
		}
	}

	private Optional<String> organizationPlan(String org) {
		try {
			return client.getOrganization(org)
					.map(OrganizationResponse::plan)
					.map(AccountPlan::name);
		} catch (GitHubApiException e) {
			return Optional.empty();
		}
	}

	/** A failed read is an account's 403, not one repository's error. */
	private boolean refusesRulesets(RepoRef ref) {
		try {
			return !client.offersRulesets(ref);
		} catch (GitHubApiException e) {
			return false;
		}
	}

}
