package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import io.github.arlol.githubcheck.ActualTypes;
import io.github.arlol.githubcheck.PklTypes;
import io.github.arlol.githubcheck.actual.ActualPages;
import io.github.arlol.githubcheck.client.GitHubApiException;
import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.client.RepoRef;
import io.github.arlol.githubcheck.client.PagesCreateRequest;
import io.github.arlol.githubcheck.client.PagesUpdateRequest;
import io.github.arlol.githubcheck.pkl.Drifty;

/**
 * Compares a declared Pages site and writes it with one request per concern:
 * how the site is built, its domain, HTTPS.
 * <p>
 * GitHub refuses to enforce HTTPS while the domain has no certificate, and does
 * not document whether a refused request keeps its other fields. Apart, the
 * refusal costs nothing but itself. The domain goes first, because the
 * certificate belongs to it.
 * <p>
 * A site the config does not declare is reported with its address and stays:
 * the config cannot bring back a site drifty switched off, nor its domain.
 */
public class PagesDriftGroup extends DriftGroup<Drifty.GroupName> {

	private static final String BUILD_TYPE_LEGACY = "legacy";

	private final boolean desiredEnabled;
	private final Drifty.Pages desired;
	private final Optional<ActualPages> actual;
	private final GitHubClient client;
	private final String owner;
	private final String repo;

	public PagesDriftGroup(
			Drifty.Pages desired,
			Optional<ActualPages> actual,
			GitHubClient client,
			RepoRef ref
	) {
		this.desiredEnabled = desired != null;
		this.desired = desired;
		this.actual = actual;
		this.client = client;
		this.owner = ref.owner();
		this.repo = ref.name();
	}

	@Override
	public Drifty.GroupName name() {
		return Drifty.GroupName.PAGES;
	}

	@Override
	protected List<DriftFix> detectDrift() {
		if (!desiredEnabled) {
			return actual.map(PagesDriftGroup::undeclared)
					.map(List::of)
					.orElse(List.of());
		}

		if (actual.isEmpty()) {
			return List.of(
					new DriftFix(new DriftItem.SectionMissing(""), this::create)
			);
		}

		ActualPages p = actual.orElseThrow();
		var build = combine(
				compare("build_type", desired.buildType, p.buildType()),
				BUILD_TYPE_LEGACY.equals(desired.buildType)
						&& p.source().isPresent()
								? combine(
										compare(
												"source.branch",
												desired.sourceBranch,
												p.source()
														.orElseThrow()
														.branch()
										),
										compare(
												"source.path",
												desired.sourcePath,
												p.source().orElseThrow().path()
										)
								)
								: List.of()
		);
		List<DriftItem> https = httpsDiffers(
				p
		) ? compare("https_enforced", desired.httpsEnforced, p.httpsEnforced())
				: List.of();

		var fixes = new ArrayList<DriftFix>();
		String domain = desired.cname == null ? null
				: ActualPages.domain(desired.cname);
		boolean domainDiffers = domain != null && !domain.equals(p.cname());
		boolean restoreHttps = https.isEmpty();
		fixes.add(
				new DriftFix(
						build,
						() -> fixBuild(
								build,
								domainDiffers ? null : domain,
								restoreHttps
						)
				)
		);
		if (domain != null && domainDiffers) {
			var item = new DriftItem.FieldMismatch("cname", domain, p.cname());
			fixes.add(
					new DriftFix(
							item,
							() -> fixDomain(item, domain, restoreHttps)
					)
			);
		}
		fixes.add(new DriftFix(https, () -> {
			writeHttps();
			return FixResult.success();
		}));
		return fixes;
	}

	private static DriftFix undeclared(ActualPages site) {
		String address = site.address() != null || site.cname().isEmpty()
				? site.address()
				: site.cname();
		return DriftFix.reported(
				new DriftItem.SectionExtra("", address),
				"drifty does not switch off a site"
						+ (address == null ? "" : " (" + address + ")")
						+ ", because the config cannot bring it and its domain back: declare pages, or exclude the group through managed"
		);
	}

	/** What GitHub leaves out of its answer is not compared. */
	private boolean httpsDiffers(ActualPages site) {
		Boolean enforced = site.httpsEnforced();
		return enforced != null && enforced != desired.httpsEnforced;
	}

	/**
	 * The POST takes neither a domain nor HTTPS, so both follow it, each
	 * attempted whatever became of the other. A site that asks for neither gets
	 * no further request: GitHub's own default is what the config wants.
	 */
	private FixResult create() {
		ActualPages site = ActualTypes.pages(
				client.createPages(
						owner,
						repo,
						buildPagesCreateRequest(desired)
				)
		);
		var refused = new ArrayList<String>();
		String domain = desired.cname == null ? ""
				: ActualPages.domain(desired.cname);
		if (desired.cname != null && !domain.equals(site.cname())) {
			try {
				site = writeDomain(domain);
			} catch (GitHubApiException e) {
				refused.add("its domain is not set: " + e.getMessage());
			}
		}
		boolean asksForHttps = !domain.isEmpty() || !desired.httpsEnforced;
		if (asksForHttps
				&& (site.httpsEnforced() == null || httpsDiffers(site))) {
			try {
				writeHttps();
			} catch (GitHubApiException e) {
				refused.add(httpsRefused(e));
			}
		}
		return refused.isEmpty() ? FixResult.success()
				: FixResult.unfixed(
						new DriftItem.SectionMissing(""),
						"the site is created, but " + String.join("; ", refused)
				);
	}

	/**
	 * A branch-built site keeps its domain in a {@code CNAME} file in the
	 * source, so a move to another source can lose a domain the check saw no
	 * drift in.
	 *
	 * @param domain the declared domain, or {@code null} where none is declared
	 *               or it drifted too and has its own fix
	 */
	private FixResult fixBuild(
			List<DriftItem> items,
			@Nullable String domain,
			boolean restoreHttps
	) {
		client.updatePages(owner, repo, buildPagesUpdateRequest(desired));
		if (domain == null || domain.isEmpty()
				|| !BUILD_TYPE_LEGACY.equals(desired.buildType)) {
			return FixResult.success();
		}
		String refused;
		try {
			refused = setDomain(domain, restoreHttps);
		} catch (GitHubApiException e) {
			refused = "its domain is not set: " + e.getMessage();
		}
		if (refused == null) {
			return FixResult.success();
		}
		String reason = "the build is changed, but " + refused;
		return new FixResult(
				items.stream()
						.map(item -> new FixResult.Unfixed(item, reason))
						.toList()
		);
	}

	private FixResult fixDomain(
			DriftItem item,
			String wanted,
			boolean restoreHttps
	) {
		String refused = setDomain(wanted, restoreHttps);
		return refused == null ? FixResult.success()
				: FixResult.unfixed(item, "the domain is set, but " + refused);
	}

	/**
	 * A new domain can cost the site its HTTPS, which the check saw no drift
	 * in.
	 *
	 * @param restoreHttps false where HTTPS drifted too and has its own fix
	 * @return why HTTPS could not be restored, or {@code null}
	 */
	private @Nullable String setDomain(String wanted, boolean restoreHttps) {
		ActualPages site = writeDomain(wanted);
		if (!restoreHttps || !httpsDiffers(site)) {
			return null;
		}
		try {
			writeHttps();
			return null;
		} catch (GitHubApiException e) {
			return httpsRefused(e);
		}
	}

	private String httpsRefused(GitHubApiException e) {
		return "https_enforced is not " + desired.httpsEnforced + ": "
				+ e.getMessage();
	}

	private ActualPages writeDomain(String wanted) {
		client.updatePagesDomain(owner, repo, wanted.isEmpty() ? null : wanted);
		ActualPages site = read();
		if (!wanted.equals(site.cname())) {
			throw notApplied("cname=" + site.cname());
		}
		return site;
	}

	private void writeHttps() {
		client.updatePages(
				owner,
				repo,
				new PagesUpdateRequest(null, null, desired.httpsEnforced)
		);
		ActualPages site = read();
		if (httpsDiffers(site)) {
			throw notApplied("https_enforced=" + site.httpsEnforced());
		}
	}

	/** The PUT answers without a body, so only a read says what it did. */
	private ActualPages read() {
		return client.getPages(owner, repo)
				.map(ActualTypes::pages)
				.orElseThrow(
						() -> new GitHubApiException(
								"GitHub accepted the change but no longer lists the site"
						)
				);
	}

	private static GitHubApiException notApplied(String kept) {
		return new GitHubApiException(
				"GitHub accepted the change but did not apply it: it still reports "
						+ kept
		);
	}

	private static PagesCreateRequest buildPagesCreateRequest(
			Drifty.Pages args
	) {
		PagesCreateRequest.Source source = null;
		if (BUILD_TYPE_LEGACY.equals(args.buildType)) {
			source = new PagesCreateRequest.Source(
					args.sourceBranch,
					args.sourcePath
			);
		}
		return new PagesCreateRequest(
				PklTypes.pagesBuildType(args.buildType),
				source
		);
	}

	private static PagesUpdateRequest buildPagesUpdateRequest(
			Drifty.Pages args
	) {
		PagesUpdateRequest.Source source = null;
		if (BUILD_TYPE_LEGACY.equals(args.buildType)) {
			source = new PagesUpdateRequest.Source(
					args.sourceBranch,
					args.sourcePath
			);
		}
		return new PagesUpdateRequest(
				PklTypes.pagesBuildType(args.buildType),
				source,
				null
		);
	}

}
