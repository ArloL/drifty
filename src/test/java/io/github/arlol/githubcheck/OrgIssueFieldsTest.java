package io.github.arlol.githubcheck;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;

import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import io.github.arlol.githubcheck.client.GitHubClient;
import io.github.arlol.githubcheck.pkl.Drifty;
import io.github.arlol.githubcheck.state.DriftyState;
import io.github.arlol.githubcheck.testsupport.Desired;
import io.github.arlol.githubcheck.testsupport.LoopbackWireMock;
import io.github.arlol.githubcheck.testsupport.SettingsServer;

/** An organization's issue fields, through the checker. */
class OrgIssueFieldsTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();
	private static final String FIELDS = "/issue-fields";
	private static final String LISTING = FIELDS + "?per_page=100";
	private static final String PRIORITY = FIELDS + "/1";
	private static final String GROUP = "org_issue_fields.";
	private static final String OPTION_STAYS = ": LEFT ALONE (drifty does not delete an option of an issue field, and sends it along in every update: issues may have it)";

	/** As GitHub answers: by name, and not in the order of the priorities. */
	private static final String LISTED = """
			[{"id": 1, "name": "Priority", "data_type": "single_select",
			  "description": "How urgent it is",
			  "visibility": "organization_members_only",
			  "options": [
			    {"id": 12, "name": "High", "description": "Today",
			     "color": "red", "priority": 2},
			    {"id": 13, "name": "Low", "description": null,
			     "color": "green", "priority": 3},
			    {"id": 11, "name": "Urgent", "description": null,
			     "color": "pink", "priority": 1}]},
			 {"id": 2, "name": "Start date", "data_type": "date",
			  "description": null, "visibility": "organization_members_only"}]
			""";

	private static final SettingsServer GITHUB = new SettingsServer();

	@RegisterExtension
	static WireMockExtension wm = WireMockExtension.newInstance()
			.options(LoopbackWireMock.options().extensions(GITHUB))
			.build();

	private final Drifty.IssueField date = Desired
			.issueField(Drifty.IssueFieldDataType.DATE);
	private final Drifty.IssueField select = Desired
			.issueField(Drifty.IssueFieldDataType.SINGLE_SELECT);

	private ArrayNode fields;

	@BeforeEach
	void setUp() {
		GITHUB.reset();
		fields = (ArrayNode) json(LISTED);
		GITHUB.serve(LISTING, LISTED, 200, (value, _) -> value);
		GITHUB.serve(FIELDS, "{}", 200, (_, body) -> {
			ObjectNode field = MAPPER.createObjectNode();
			field.put("id", 3);
			field.put("visibility", "organization_members_only");
			fields.add(field);
			return write(field, body);
		});
		GITHUB.serve(
				PRIORITY,
				"{}",
				200,
				(_, body) -> write((ObjectNode) fields.get(0), body)
		);
		wm.stubFor(any(anyUrl()).willReturn(ok()));
		wm.stubFor(
				get(urlPathEqualTo("/orgs/acme"))
						.willReturn(okJson("{\"login\": \"acme\"}"))
		);
	}

	/**
	 * What is sent replaces what was there, the options as a list, and one
	 * without an id is a new one. An option keeps its description over a null
	 * (tried on 2026-12-27).
	 */
	private JsonNode write(ObjectNode field, JsonNode body) {
		var descriptions = new HashMap<Integer, JsonNode>();
		for (JsonNode option : field.path("options")) {
			descriptions
					.put(option.get("id").asInt(), option.get("description"));
		}
		field.setAll((ObjectNode) body.deepCopy());
		if ("restricted".equals(field.path("visibility").asText())) {
			field.put("visibility", "organization_members_only");
		}
		int id = 100;
		for (JsonNode option : field.path("options")) {
			if (!option.has("id")) {
				((ObjectNode) option).put("id", id++);
			} else if (option.path("description").isNull()) {
				((ObjectNode) option).set(
						"description",
						descriptions.get(option.get("id").asInt())
				);
			}
		}
		GITHUB.has(LISTING, fields.toString());
		return field;
	}

	@Test
	void undeclaredSendsNothing() {
		assertThat(run(true, null).status()).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.requests()).isEmpty();
	}

	@Test
	void aFieldWithOnlyItsTypeIsAcceptedAsItIs() {
		assertThat(
				run(true, Map.of("Priority", select, "Start date", date))
						.status()
		).isEqualTo(CheckResult.Status.OK);
		assertThat(GITHUB.writes()).isEmpty();
	}

	/**
	 * {@code organization_members_only} is what the config calls restricted.
	 */
	@Test
	void whatGitHubHasMatches() {
		assertThat(
				run(
						true,
						declaring(
								select.withDescription("How urgent it is")
										.withVisibility(
												Drifty.IssueFieldVisibility.RESTRICTED
										)
										.withOptions(
												List.of(
														option(
																"Urgent"
														).withDescription(""),
														option(
																"High"
														).withColor(
																Drifty.IssueTypeColor.RED
														)
																.withDescription(
																		"Today"
																),
														option("Low")
												)
										)
						)
				).status()
		).isEqualTo(CheckResult.Status.OK);
	}

	/** Without options in the request GitHub leaves them alone. */
	@Test
	void aFixOfTheFieldLeavesItsOptionsOut() {
		var declared = declaring(
				select.withVisibility(Drifty.IssueFieldVisibility.ALL)
		);

		assertThat(run(false, declared).diffs()).containsExactly(
				GROUP + "Priority.visibility: want=all got=restricted"
		);
		assertThat(messages(run(true, declared)))
				.containsExactly(GROUP + "Priority.visibility: FIXED");
		assertThat(GITHUB.writes()).containsExactly(
				"PATCH " + PRIORITY
						+ " {\"name\":\"Priority\",\"description\":\"How urgent it is\",\"visibility\":\"all\"}"
		);
		assertThat(run(false, declared).diffs()).isEmpty();
	}

	@Test
	void anEmptyDescriptionRemovesIt() {
		var declared = declaring(select.withDescription(""));

		assertThat(messages(run(true, declared)))
				.containsExactly(GROUP + "Priority.description: FIXED");
		assertThat(GITHUB.writes()).containsExactly(
				"PATCH " + PRIORITY
						+ " {\"name\":\"Priority\",\"description\":null}"
		);
	}

	/** GitHub takes a null, but keeps the text. */
	@Test
	void anEmptyDescriptionOfAnOptionRemovesIt() {
		var declared = declaring(
				select.withOptions(
						List.of(
								option("Urgent").withDescription(""),
								option("High").withDescription(""),
								option("Low"),
								option("New").withDescription("")
						)
				)
		);

		assertThat(messages(run(true, declared))).containsExactlyInAnyOrder(
				GROUP + "Priority.options.High.description: FIXED",
				GROUP + "Priority.options.New: FIXED"
		);
		assertThat(GITHUB.writes()).containsExactly(
				"PATCH " + PRIORITY
						+ " {\"name\":\"Priority\",\"description\":\"How urgent it is\",\"options\":["
						+ "{\"id\":11,\"name\":\"Urgent\",\"description\":null,\"color\":\"pink\",\"priority\":1},"
						+ "{\"id\":12,\"name\":\"High\",\"description\":\"\",\"color\":\"red\",\"priority\":2},"
						+ "{\"id\":13,\"name\":\"Low\",\"description\":null,\"color\":\"green\",\"priority\":3},"
						+ "{\"name\":\"New\",\"description\":null,\"color\":\"gray\",\"priority\":4}]}"
		);
		assertThat(run(false, declared).status())
				.isEqualTo(CheckResult.Status.OK);
	}

	/**
	 * Every option GitHub has goes out with its id and what the config leaves
	 * open, or its values on the issues might be lost. An undeclared one keeps
	 * its place.
	 */
	@Test
	void anUpdateCarriesEveryOptionWithItsId() {
		var declared = declaring(
				select.withOptions(
						List.of(
								option("low")
										.withColor(Drifty.IssueTypeColor.BLUE),
								option("Later").withDescription("Someday"),
								option("Urgent").withDescription("Now")
						)
				)
		);

		assertThat(run(false, declared).diffs()).containsExactly(
				GROUP + "Priority.options.low.name: want=low got=Low",
				GROUP + "Priority.options.low.color: want=blue got=green",
				GROUP + "Priority.options.Later: missing",
				GROUP + "Priority.options.Urgent.description: want=Now got=",
				GROUP + "Priority.options: want=[Low, Urgent] got=[Urgent, Low]",
				GROUP + "Priority.options.High: extra (should not exist)"
		);
		assertThat(messages(run(true, declared))).containsExactlyInAnyOrder(
				GROUP + "Priority.options.low.name: FIXED",
				GROUP + "Priority.options.low.color: FIXED",
				GROUP + "Priority.options.Later: FIXED",
				GROUP + "Priority.options.Urgent.description: FIXED",
				GROUP + "Priority.options: FIXED",
				GROUP + "Priority.options.High" + OPTION_STAYS
		);
		assertThat(GITHUB.writes()).containsExactly(
				"PATCH " + PRIORITY
						+ " {\"name\":\"Priority\",\"description\":\"How urgent it is\",\"options\":["
						+ "{\"id\":13,\"name\":\"low\",\"description\":null,\"color\":\"blue\",\"priority\":1},"
						+ "{\"name\":\"Later\",\"description\":\"Someday\",\"color\":\"gray\",\"priority\":2},"
						+ "{\"id\":12,\"name\":\"High\",\"description\":\"Today\",\"color\":\"red\",\"priority\":3},"
						+ "{\"id\":11,\"name\":\"Urgent\",\"description\":\"Now\",\"color\":\"pink\",\"priority\":4}]}"
		);
		assertThat(run(false, declared).diffs()).containsExactly(
				GROUP + "Priority.options.High: extra (should not exist)"
		);
	}

	/** Under another name an option is a new one, and the old one stays. */
	@Test
	void aRenamedOptionIsCreatedBesideTheOldOne() {
		var declared = declaring(
				select.withOptions(
						List.of(
								option("Critical"),
								option("High"),
								option("Low")
						)
				)
		);

		assertThat(messages(run(true, declared))).containsExactlyInAnyOrder(
				GROUP + "Priority.options.Critical: FIXED",
				GROUP + "Priority.options.Urgent" + OPTION_STAYS
		);
		assertThat(sentOptions()).containsExactly(
				"null Critical",
				"11 Urgent",
				"12 High",
				"13 Low"
		);
	}

	/** Left out of the request, it would be deleted. */
	@Test
	void anOptionAddedSinceTheCheckIsSentAlong() {
		var declared = declaring(
				select.withOptions(
						List.of(
								option("Urgent"),
								option("High")
										.withColor(Drifty.IssueTypeColor.BLUE),
								option("Low")
						)
				)
		);
		var added = json(LISTED);
		((ArrayNode) added.get(0).get("options")).addObject()
				.put("id", 14)
				.put("name", "Someday")
				.put("color", "gray")
				.put("priority", 4);
		GITHUB.hasAfterNextGet(LISTING, added.toString());

		run(true, declared);

		assertThat(sentOptions()).containsExactly(
				"11 Urgent",
				"12 High",
				"13 Low",
				"14 Someday"
		);
	}

	@Test
	void aFieldDeletedSinceTheCheckIsNotWritten() {
		GITHUB.hasAfterNextGet(LISTING, "[]");

		assertThat(
				messages(
						run(true, declaring(select.withDescription("Another")))
				)
		).containsExactly(
				GROUP + "Priority.description: FAILED (the field has been deleted since the check)"
		);
		assertThat(GITHUB.writes()).isEmpty();
	}

	/** The request must name a color, and drifty does not make one up. */
	@Test
	void anOptionWithoutAColorStopsTheUpdateOfTheOptions() {
		GITHUB.has(LISTING, LISTED.replace("\"green\"", "null"));

		assertThat(
				messages(
						run(
								true,
								declaring(
										select.withOptions(
												List.of(
														option("Low"),
														option("Urgent"),
														option("High")
												)
										)
								)
						)
				)
		).containsExactly(
				GROUP + "Priority.options: FAILED (GitHub does not say which color the options [Low] have, and an update has to carry it: declare one)"
		);
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void anOptionGitHubReplacedIsReported() {
		GITHUB.serve(PRIORITY, "{}", 200, (_, body) -> {
			JsonNode field = write((ObjectNode) fields.get(0), body);
			((ObjectNode) field.get("options").get(0)).put("id", 99);
			return field;
		});

		assertThat(
				messages(
						run(
								true,
								declaring(
										select.withOptions(
												List.of(
														option("Urgent"),
														option("High"),
														option("Low").withColor(
																Drifty.IssueTypeColor.BLUE
														)
												)
										)
								)
						)
				)
		).containsExactly(
				GROUP + "Priority.options.Low.color: FAILED (GitHub no longer has the options [Urgent] under their old ids: issues may have lost them)"
		);
	}

	@Test
	void aVisibilityNobodyAskedForIsReported() {
		GITHUB.serve(PRIORITY, "{}", 200, (_, body) -> {
			ObjectNode field = (ObjectNode) fields.get(0);
			write(field, body);
			return field.put("visibility", "all");
		});

		assertThat(
				messages(
						run(true, declaring(select.withDescription("Another")))
				)
		).containsExactly(
				GROUP + "Priority.description: FAILED (GitHub changed the visibility, which nobody asked for, to all)"
		);
	}

	/** The config calls both restricted. */
	@Test
	void anotherWordForTheSameVisibilityIsNoChange() {
		GITHUB.serve(PRIORITY, "{}", 200, (_, body) -> {
			ObjectNode field = (ObjectNode) fields.get(0);
			write(field, body);
			return field.put("visibility", "restricted");
		});

		assertThat(
				messages(
						run(true, declaring(select.withDescription("Another")))
				)
		).containsExactly(GROUP + "Priority.description: FIXED");
	}

	@Test
	void anOrderTheWriteBrokeIsReported() {
		GITHUB.serve(PRIORITY, "{}", 200, (_, body) -> {
			JsonNode field = write((ObjectNode) fields.get(0), body);
			long last = field.get("options").size();
			for (JsonNode option : field.get("options")) {
				((ObjectNode) option).put("priority", last--);
			}
			return field;
		});

		assertThat(
				messages(
						run(
								true,
								declaring(
										select.withOptions(
												List.of(
														option("Urgent"),
														option(
																"High"
														).withDescription(
																"Now"
														),
														option("Low")
												)
										)
								)
						)
				)
		).containsExactly(
				GROUP + "Priority.options.High.description: FAILED (may not be fixed, since the fix failed for "
						+ GROUP
						+ "Priority.options: GitHub accepted the change but did not apply it)"
		);
	}

	@Test
	void anIgnoredChangeIsNotFixed() {
		GITHUB.serve(
				PRIORITY,
				"{}",
				200,
				(_, body) -> write(
						(ObjectNode) fields.get(0),
						((ObjectNode) body).without("visibility")
				)
		);

		assertThat(
				messages(
						run(
								true,
								declaring(
										select.withDescription("Another")
												.withVisibility(
														Drifty.IssueFieldVisibility.ALL
												)
								)
						)
				)
		).containsExactlyInAnyOrder(
				GROUP + "Priority.description: FIXED",
				GROUP + "Priority.visibility: FAILED (GitHub accepted the change but did not apply it)"
		);
	}

	@Test
	void aRefusedUpdateIsNotRepeated() {
		GITHUB.refuse(_ -> true);

		assertThat(
				run(
						true,
						declaring(
								select.withDescription("Another")
										.withVisibility(
												Drifty.IssueFieldVisibility.ALL
										)
						)
				).fixReports()
		).hasSize(2).noneMatch(CheckResult.FixReport::fixed);
		assertThat(GITHUB.writes()).hasSize(1);
	}

	/** Not even its description: the field may be another one altogether. */
	@Test
	void aFieldOfAnotherTypeIsOnlyReported() {
		var declared = Map.of(
				"Priority",
				Desired.issueField(Drifty.IssueFieldDataType.TEXT)
						.withDescription("Another"),
				"Start date",
				date
		);

		assertThat(run(false, declared).diffs()).containsExactly(
				GROUP + "Priority.data_type: want=text got=single_select"
		);
		assertThat(run(false, declared).fixPreview()).isEmpty();
		assertThat(messages(run(true, declared))).containsExactly(
				GROUP + "Priority.data_type: LEFT ALONE (GitHub cannot change the type of an issue field, and drifty does not recreate one: its values on the issues would be lost)"
		);
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void aNameInAnotherCaseIsCorrected() {
		var declared = Map.of("priority", select, "Start date", date);

		assertThat(messages(run(true, declared)))
				.containsExactly(GROUP + "priority.name: FIXED");
		assertThat(GITHUB.writes()).containsExactly(
				"PATCH " + PRIORITY
						+ " {\"name\":\"priority\",\"description\":\"How urgent it is\"}"
		);
	}

	@Test
	void aMissingFieldIsCreatedAndAnExtraOneStays() {
		var declared = Map.of(
				"Priority",
				select,
				"Area",
				Desired.issueField(Drifty.IssueFieldDataType.MULTI_SELECT)
						.withVisibility(Drifty.IssueFieldVisibility.RESTRICTED)
						.withOptions(
								List.of(
										option("Web")
												.withDescription("The site"),
										option("App").withColor(
												Drifty.IssueTypeColor.BLUE
										)
								)
						)
		);

		assertThat(run(false, declared).diffs()).containsExactly(
				GROUP + "Area: missing",
				GROUP + "Start date: extra (should not exist)"
		);
		assertThat(messages(run(true, declared))).containsExactlyInAnyOrder(
				GROUP + "Area: FIXED",
				GROUP + "Start date: LEFT ALONE (drifty does not delete an issue field: its values on the issues would go with it)"
		);
		assertThat(GITHUB.writes()).containsExactly(
				"POST " + FIELDS
						+ " {\"name\":\"Area\",\"data_type\":\"multi_select\",\"visibility\":\"restricted\",\"options\":["
						+ "{\"name\":\"Web\",\"description\":\"The site\",\"color\":\"gray\",\"priority\":1},"
						+ "{\"name\":\"App\",\"color\":\"blue\",\"priority\":2}]}"
		);
		assertThat(run(false, declared).diffs()).containsExactly(
				GROUP + "Start date: extra (should not exist)"
		);
	}

	@Test
	void aNewFieldGitHubChangedIsNotFixed() {
		GITHUB.serve(
				FIELDS,
				"{}",
				200,
				(_, body) -> ((ObjectNode) body.deepCopy()).put("id", 3)
						.put("visibility", "organization_members_only")
		);
		var declared = Map.of(
				"Priority",
				select,
				"Start date",
				date,
				"Due",
				date.withVisibility(Drifty.IssueFieldVisibility.ALL)
		);

		assertThat(messages(run(true, declared))).containsExactly(
				GROUP + "Due: FAILED (created, but GitHub did not apply all of it: Due.visibility: want=all got=restricted)"
		);
	}

	@Test
	void aSelectFieldIsNotCreatedWithoutOptions() {
		var declared = Map
				.of("Priority", select, "Start date", date, "Area", select);

		assertThat(run(false, declared).diffs()).containsExactly(
				GROUP + "Area: missing, and GitHub creates such a field only with options: declare them"
		);
		assertThat(messages(run(true, declared))).singleElement()
				.asString()
				.contains("Area: FAILED (");
		assertThat(GITHUB.writes()).isEmpty();
	}

	@Test
	void aRefusedReadIsReportedAndNothingSent() {
		GITHUB.fail(LISTING, 403, "{\"message\": \"Resource not accessible\"}");
		var declared = Map.of("Due", date);

		assertThat(run(false, declared).diffs()).containsExactly(
				"org_issue_fields: want=[Due] unavailable: HTTP 403 GET /issue-fields on acme: Resource not accessible"
		);
		run(true, declared);
		assertThat(GITHUB.writes()).isEmpty();
	}

	@ParameterizedTest
	@CsvSource(
			delimiter = '|',
			textBlock = """
					dataType = "date"; options { new { name = "a" } } | Only a single_select or multi_select issue field has options.
					dataType = "multi_select"; options {}             | options must name at least one.
					dataType = "single_select"; options { new { name = "a" }; new { name = "a" } } | Two options of an issue field have the same name.
					dataType = "single_select"; options { new { name = "a " } } | must not be empty or have a space at either end.
					description = "x"                                 | dataType
					"""
	)
	void whatGitHubWouldRefuseDoesNotLoad(
			String field,
			String message,
			@TempDir Path dir
	) throws IOException {
		Path config = dir.resolve("config.pkl");
		Files.writeString(
				config,
				"""
						amends "%s"

						organizations { ["acme"] { issueFields { ["F"] { %s } } } }
						"""
						.formatted(
								Path.of("config/drifty.pkl")
										.toAbsolutePath()
										.toUri(),
								field
						)
		);

		assertThatThrownBy(() -> PklConfigLoader.load(config))
				.hasMessageContaining(message);
	}

	private Map<String, Drifty.IssueField> declaring(Drifty.IssueField field) {
		return Map.of("Priority", field, "Start date", date);
	}

	private static Drifty.IssueFieldOption option(String name) {
		return Desired.issueFieldOption(name);
	}

	/** Id and name of each option in the only write. */
	private static List<String> sentOptions() {
		assertThat(GITHUB.writes()).hasSize(1);
		String write = GITHUB.writes().getFirst();
		return StreamSupport
				.stream(
						json(write.substring(write.indexOf('{'))).get("options")
								.spliterator(),
						false
				)
				.map(
						option -> option.path("id").asText("null") + " "
								+ option.get("name").asText()
				)
				.toList();
	}

	private static JsonNode json(String text) {
		try {
			return MAPPER.readTree(text);
		} catch (JsonProcessingException e) {
			throw new IllegalArgumentException(e);
		}
	}

	private static CheckResult.Entry run(
			boolean fix,
			@Nullable Map<String, Drifty.IssueField> fields
	) {
		CheckResult.Entry entry = new OrganizationChecker(
				new GitHubClient(
						wm.getRuntimeInfo().getHttpBaseUrl(),
						"test-token"
				),
				fix,
				Map.of(),
				new DriftyState()
		).check(
				"acme",
				Desired.organization()
						.withIssueFields(fields)
						.withManaged(
								new Drifty.OrgManaged(
										Drifty.ManageMode.ONLY,
										List.of(
												Drifty.OrgGroupName.ORG_ISSUE_FIELDS
										)
								)
						),
				List.of()
		);
		assertThat(entry.error()).isNull();
		return entry;
	}

	private static List<String> messages(CheckResult.Entry entry) {
		return entry.fixReports()
				.stream()
				.map(CheckResult.FixReport::message)
				.toList();
	}

}
