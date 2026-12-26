package io.github.arlol.githubcheck.testsupport;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.extension.ResponseDefinitionTransformerV2;
import com.github.tomakehurst.wiremock.http.RequestMethod;
import com.github.tomakehurst.wiremock.http.ResponseDefinition;
import com.github.tomakehurst.wiremock.stubbing.ServeEvent;

/**
 * GitHub's side of which repositories may have runners of their own. The list
 * is stored apart from the switch and applies as soon as that is
 * {@code selected}. What GitHub does with a list written before that has not
 * been tried, so a test chooses. After every write it notes who may have
 * runners.
 */
public final class SelfHostedRunnersServer
		implements ResponseDefinitionTransformerV2 {

	/** What becomes of a list written while the switch is not on. */
	public enum EarlyList {
		KEPT, REFUSED, IGNORED
	}

	private static final String PATH = "/actions/permissions/self-hosted-runners";
	private static final Pattern MODE = Pattern
			.compile("\"enabled_repositories\"\\s*:\\s*\"(\\w+)\"");

	public static final Map<String, Long> REPOSITORIES = Map
			.of("one", 1L, "two", 2L, "three", 3L);

	private String mode;
	private List<Long> list;
	private EarlyList early;
	private boolean refusingLists;
	private boolean refusingListsOnceOn;
	private boolean ignoring;
	private int modeStatus;
	private final List<String> requests = new ArrayList<>();
	private final List<String> allowed = new ArrayList<>();

	public synchronized void reset(String mode, String... names) {
		this.mode = mode;
		list = ids(names);
		early = EarlyList.KEPT;
		refusingLists = false;
		refusingListsOnceOn = false;
		ignoring = false;
		modeStatus = 204;
		requests.clear();
		allowed.clear();
	}

	public synchronized void early(EarlyList early) {
		this.early = early;
	}

	/** Refuses every list, under {@code selected} too. */
	public synchronized void refuseLists() {
		refusingLists = true;
	}

	public synchronized void refuseListsOnceOn() {
		refusingListsOnceOn = true;
	}

	public synchronized void refuseMode() {
		modeStatus = 409;
	}

	public synchronized void ignoreWrites() {
		ignoring = true;
	}

	public synchronized String mode() {
		return mode;
	}

	public synchronized List<String> requests() {
		return List.copyOf(requests);
	}

	/** Who could have runners after each write, in order. */
	public synchronized List<String> allowed() {
		return List.copyOf(allowed);
	}

	@Override
	public synchronized ResponseDefinition transform(ServeEvent event) {
		var request = event.getRequest();
		int at = request.getUrl().indexOf(PATH);
		if (at < 0) {
			return event.getResponseDefinition();
		}
		String path = request.getUrl()
				.substring(at + PATH.length())
				.replaceAll("\\?.*", "");
		requests.add(request.getMethod() + " " + path);
		if (!RequestMethod.PUT.equals(request.getMethod())) {
			return get(path).build();
		}
		var response = path.isEmpty() ? putMode(request.getBodyAsString())
				: putList(request.getBodyAsString());
		allowed.add(mode.equals("selected") ? names().toString() : mode);
		return response.build();
	}

	private ResponseDefinitionBuilder get(String path) {
		if (path.isEmpty()) {
			return okJson("{\"enabled_repositories\": \"" + mode + "\"}");
		}
		if (!mode.equals("selected")) {
			return refused();
		}
		return okJson(
				names().stream()
						.map(
								name -> "{\"id\": " + REPOSITORIES.get(name)
										+ ", \"name\": \"" + name
										+ "\", \"archived\": false}"
						)
						.collect(
								Collectors.joining(
										",",
										"{\"total_count\": " + list.size()
												+ ", \"repositories\": [",
										"]}"
								)
						)
		);
	}

	private ResponseDefinitionBuilder putMode(String body) {
		if (modeStatus != 204) {
			return aResponse().withStatus(modeStatus)
					.withBody("{\"message\": \"The enterprise decides\"}");
		}
		var matcher = MODE.matcher(body);
		if (matcher.find() && !ignoring) {
			mode = matcher.group(1);
		}
		return aResponse().withStatus(204);
	}

	private ResponseDefinitionBuilder putList(String body) {
		boolean on = mode.equals("selected");
		if (refusingLists || on && refusingListsOnceOn
				|| !on && early == EarlyList.REFUSED) {
			return refused();
		}
		if (!ignoring && (on || early == EarlyList.KEPT)) {
			list = Pattern.compile("\\d+")
					.matcher(body)
					.results()
					.map(match -> Long.valueOf(match.group()))
					.toList();
		}
		return aResponse().withStatus(204);
	}

	private static ResponseDefinitionBuilder refused() {
		return aResponse().withStatus(409)
				.withBody("{\"message\": \"Not for these repositories\"}");
	}

	private TreeSet<String> names() {
		return REPOSITORIES.entrySet()
				.stream()
				.filter(entry -> list.contains(entry.getValue()))
				.map(Map.Entry::getKey)
				.collect(Collectors.toCollection(TreeSet::new));
	}

	private static List<Long> ids(String... names) {
		return List.of(names).stream().map(REPOSITORIES::get).toList();
	}

	@Override
	public String getName() {
		return "self-hosted-runners";
	}

}
