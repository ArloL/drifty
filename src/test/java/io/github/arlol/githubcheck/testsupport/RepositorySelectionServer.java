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
 * GitHub's side of a setting for all, selected or no repositories, as it was
 * seen on 2026-12-26 for runners of their own, and assumed for the others:
 * under another value than {@code selected} the list answers 409 to GET and
 * PUT, and is remembered. After every write it notes which repositories the
 * setting holds for.
 */
public final class RepositorySelectionServer
		implements ResponseDefinitionTransformerV2 {

	private static final Pattern MODE = Pattern
			.compile("\"enabled_repositories\"\\s*:\\s*\"(\\w+)\"");

	public static final Map<String, Long> REPOSITORIES = Map
			.of("one", 1L, "two", 2L, "three", 3L);

	private final String path;
	/** Seen for runners. For Copilot GitHub's description calls it optional. */
	private final String archived;
	private String mode;
	private List<Long> list;
	private boolean refusingLists;
	private boolean ignoring;
	private int readStatus;
	private int modeStatus;
	private String refusal;
	private boolean losingAnswer;
	private final List<String> requests = new ArrayList<>();
	private final List<String> allowed = new ArrayList<>();

	/** @param path the switch's, below the organization */
	public RepositorySelectionServer(String path) {
		this.path = path;
		archived = path.startsWith("/copilot") ? "" : ", \"archived\": false";
	}

	public synchronized void reset(String mode, String... names) {
		this.mode = mode;
		list = ids(names);
		refusingLists = false;
		refusal = "Not for these repositories";
		ignoring = false;
		readStatus = 200;
		modeStatus = 204;
		losingAnswer = false;
		requests.clear();
		allowed.clear();
	}

	/** Refuses every list, under {@code selected} too. */
	public synchronized void refuseLists() {
		refusingLists = true;
	}

	/** Refuses every list with this text. */
	public synchronized void refuseLists(String message) {
		refusingLists = true;
		refusal = message;
	}

	public synchronized void refuseReads(int status) {
		readStatus = status;
	}

	public synchronized void refuseMode() {
		modeStatus = 409;
	}

	/** Applies the next switch, and answers it with a 502. */
	public synchronized void loseNextAnswer() {
		losingAnswer = true;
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

	/** Whom the setting held for after each write, in order. */
	public synchronized List<String> allowed() {
		return List.copyOf(allowed);
	}

	@Override
	public synchronized ResponseDefinition transform(ServeEvent event) {
		var request = event.getRequest();
		int at = request.getUrl().indexOf(path);
		if (at < 0) {
			return event.getResponseDefinition();
		}
		String below = request.getUrl()
				.substring(at + path.length())
				.replaceAll("\\?.*", "");
		requests.add(request.getMethod() + " " + below);
		if (!RequestMethod.PUT.equals(request.getMethod())) {
			return get(below).build();
		}
		var response = below.isEmpty() ? putMode(request.getBodyAsString())
				: putList(request.getBodyAsString());
		allowed.add(mode.equals("selected") ? names().toString() : mode);
		return response.build();
	}

	private ResponseDefinitionBuilder get(String below) {
		if (readStatus != 200) {
			return aResponse().withStatus(readStatus)
					.withBody("{\"message\": \"Not for you\"}");
		}
		if (below.isEmpty()) {
			return okJson("{\"enabled_repositories\": \"" + mode + "\"}");
		}
		if (!mode.equals("selected")) {
			return refused();
		}
		return okJson(
				names().stream()
						.map(
								name -> "{\"id\": " + REPOSITORIES.get(name)
										+ ", \"name\": \"" + name + "\""
										+ archived + "}"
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
		if (losingAnswer) {
			losingAnswer = false;
			return aResponse().withStatus(502);
		}
		return aResponse().withStatus(204);
	}

	private ResponseDefinitionBuilder putList(String body) {
		if (refusingLists || !mode.equals("selected")) {
			return refused();
		}
		if (!ignoring) {
			list = Pattern.compile("\\d+")
					.matcher(body)
					.results()
					.map(match -> Long.valueOf(match.group()))
					.toList();
		}
		return aResponse().withStatus(204);
	}

	private ResponseDefinitionBuilder refused() {
		return aResponse().withStatus(409)
				.withBody("{\"message\": \"" + refusal + "\"}");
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
		return "repository-selection";
	}

}
