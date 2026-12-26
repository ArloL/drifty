package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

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
 * GitHub refuses a request that names HTTPS while the site's address has no
 * certificate, also where it would change nothing. Apart, the refusal costs
 * nothing but itself, and HTTPS is only sent where it still differs once the
 * domain is written. A github.io address never takes the setting.
 * <p>
 * A site the config does not declare is reported with its address and stays:
 * the config cannot bring back a site drifty switched off, nor its domain.
 */
public class PagesDriftGroup extends DriftGroup<Drifty.GroupName> {

	private static final String BUILD_TYPE_LEGACY = "legacy";

	private static final String HTTPS_ALWAYS = "GitHub always enforces HTTPS on a github.io address, so httpsEnforced = false is only for a site with a domain of its own";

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
		var fixes = new ArrayList<DriftFix>();
		String domain = desired.cname == null ? null
				: ActualPages.domain(desired.cname);
		boolean domainDiffers = domain != null && !domain.equals(p.cname());
		boolean httpsDrifted = httpsDiffers(p);
		// What the fixes before the one for HTTPS made of the site.
		var latest = new AtomicReference<>(p);
		fixes.add(
				new DriftFix(
						build,
						() -> fixBuild(
								build,
								p.cname(),
								!httpsDrifted && !domainDiffers,
								latest
						)
				)
		);
		if (domain != null && domainDiffers) {
			var item = new DriftItem.FieldMismatch("cname", domain, p.cname());
			fixes.add(
					new DriftFix(
							item,
							() -> fixDomain(item, domain, !httpsDrifted, latest)
					)
			);
		}
		if (httpsDrifted) {
			fixes.add(httpsFix(p, domain == null ? p.cname() : domain, latest));
		}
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

	private DriftFix httpsFix(
			ActualPages p,
			String domain,
			AtomicReference<ActualPages> latest
	) {
		if (!desired.httpsEnforced && domain.isEmpty()) {
			return DriftFix.reported(
					new DriftItem.Unavailable(
							"https_enforced",
							false,
							HTTPS_ALWAYS
					),
					HTTPS_ALWAYS
			);
		}
		var item = new DriftItem.FieldMismatch(
				"https_enforced",
				desired.httpsEnforced,
				p.httpsEnforced()
		);
		return new DriftFix(item, () -> {
			String refused = settleHttps(latest.get());
			return refused == null ? FixResult.success()
					: FixResult.unfixed(item, refused);
		});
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
			String reason = writeHttps(site);
			if (reason != null) {
				refused.add(reason);
			}
		}
		return refused.isEmpty() ? FixResult.success()
				: FixResult.unfixed(
						new DriftItem.SectionMissing(""),
						"the site is created, but " + String.join("; ", refused)
				);
	}

	/**
	 * A request that names a source and no domain takes the site's domain away,
	 * so the one GitHub has goes along, declared or not. One that drifted goes
	 * along too: GitHub may refuse the domain that is to replace it.
	 *
	 * @param domain the site's domain, or {@code ""} where it has none
	 */
	private FixResult fixBuild(
			List<DriftItem> items,
			String domain,
			boolean restoreHttps,
			AtomicReference<ActualPages> latest
	) {
		boolean keepsDomain = !domain.isEmpty()
				&& BUILD_TYPE_LEGACY.equals(desired.buildType);
		client.updatePages(
				owner,
				repo,
				buildPagesUpdateRequest(desired, keepsDomain ? domain : null)
		);
		if (!keepsDomain) {
			return FixResult.success();
		}
		String refused;
		try {
			ActualPages site = read();
			if (!domain.equals(site.cname())) {
				site = writeDomain(domain);
			}
			latest.set(site);
			refused = restoreHttps ? settleHttps(site) : null;
		} catch (GitHubApiException e) {
			refused = "its domain " + domain + " may be gone: "
					+ e.getMessage();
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
			boolean restoreHttps,
			AtomicReference<ActualPages> latest
	) {
		ActualPages site = writeDomain(wanted);
		latest.set(site);
		// A new domain can cost the site its HTTPS, which the check saw no
		// drift in.
		String refused = restoreHttps ? settleHttps(site) : null;
		return refused == null ? FixResult.success()
				: FixResult.unfixed(item, "the domain is set, but " + refused);
	}

	private ActualPages writeDomain(String wanted) {
		client.updatePagesDomain(owner, repo, wanted.isEmpty() ? null : wanted);
		ActualPages site = read();
		if (!wanted.equals(site.cname())) {
			throw notApplied("cname=" + site.cname());
		}
		return site;
	}

	/**
	 * GitHub changes HTTPS along with the domain, and refuses even a request
	 * that would change nothing, so one is sent only where the site still
	 * differs.
	 *
	 * @return why HTTPS is not what the config wants, or {@code null}
	 */
	private @Nullable String settleHttps(ActualPages site) {
		return httpsDiffers(site) ? writeHttps(site) : null;
	}

	private @Nullable String writeHttps(ActualPages site) {
		String refused;
		if (!desired.httpsEnforced && site.cname().isEmpty()) {
			refused = HTTPS_ALWAYS;
		} else {
			try {
				client.updatePages(
						owner,
						repo,
						new PagesUpdateRequest(
								null,
								null,
								null,
								desired.httpsEnforced
						)
				);
				ActualPages after = read();
				if (!httpsDiffers(after)) {
					return null;
				}
				refused = notApplied("https_enforced=" + after.httpsEnforced())
						.getMessage();
			} catch (GitHubApiException e) {
				refused = e.getMessage();
			}
		}
		return "https_enforced is not " + desired.httpsEnforced + ": "
				+ refused;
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
			Drifty.Pages args,
			@Nullable String domain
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
				domain,
				null
		);
	}

}
