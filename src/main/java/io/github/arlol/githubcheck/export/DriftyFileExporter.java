package io.github.arlol.githubcheck.export;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Assembles the exported file around the two blocks {@link AccountExporter}
 * builds one entry of at a time.
 * <p>
 * The header names every login the run reached rather than taking a separate
 * list: {@code organizations} and {@code users} already carry one field per
 * account, keyed by login, so reading their names back is what the file itself
 * says was exported — a login that failed before it ever became an entry is not
 * part of that claim, which is the header's job, not a discrepancy. It has no
 * time: two exports of the same state are the same file.
 */
public final class DriftyFileExporter {

	private DriftyFileExporter() {
	}

	private static final String UNKNOWN_SECRETS_NOTE = "GitHub does not show these values, and drifty sends nothing that would replace them. Once you have one, delete its line and set the value under the same key in DRIFTY_GITHUB_SECRETS.";

	/** @param unknownSecrets the key of every secret in the file */
	public static String file(
			String schemaUri,
			String version,
			List<PklNode.Member> organizations,
			List<PklNode.Member> users,
			List<String> unknownSecrets
	) {
		var out = new StringBuilder();
		out.append("/// Exported by drifty ")
				.append(version)
				.append(" from ")
				.append(logins(organizations, users))
				.append(".\n");
		out.append(
				"/// Only settings that differ from the schema defaults are listed; everything\n"
		);
		out.append(
				"/// absent is at GitHub's default or, where a note says so, the organization's.\n"
		);
		// PklWriter, not raw interpolation: schemaUri reaches here
		// already normalized to a file: URI by SchemaDefaults when it names a
		// filesystem path, but quoting it too is defence in depth against the
		// same class of bug an early review already caught once for mapping
		// keys — a string dropped straight into Pkl source is not
		// necessarily valid Pkl source.
		PklWriter.writeAmends(out, schemaUri);
		out.append('\n');
		out.append(
				PklWriter.write(
						new PklNode.Obj(
								file(organizations, users, unknownSecrets)
						)
				)
		);
		return out.toString();
	}

	private static List<PklNode.Member> file(
			List<PklNode.Member> organizations,
			List<PklNode.Member> users,
			List<String> unknownSecrets
	) {
		var members = new ArrayList<PklNode.Member>();
		if (!unknownSecrets.isEmpty()) {
			members.add(Fields.note(UNKNOWN_SECRETS_NOTE));
			members.add(
					new PklNode.Field(
							"unknownSecrets",
							new PklNode.Listing(
									unknownSecrets.stream()
											.map(
													key -> (PklNode) PklNode.Scalar
															.of(key)
											)
											.toList(),
									false
							)
					)
			);
		}
		members.add(
				new PklNode.Field(
						"organizations",
						new PklNode.Mapping(organizations)
				)
		);
		if (!users.isEmpty()) {
			members.add(new PklNode.Field("users", new PklNode.Mapping(users)));
		}
		return members;
	}

	private static String logins(
			List<PklNode.Member> organizations,
			List<PklNode.Member> users
	) {
		return Stream.concat(organizations.stream(), users.stream())
				.map(DriftyFileExporter::login)
				.collect(Collectors.joining(", "));
	}

	private static String login(PklNode.Member entry) {
		return switch (entry) {
		case PklNode.Field field -> field.name();
		// Every account entry AccountExporter hands back is a keyed field;
		// a Note here would mean a caller passed the wrong list.
		case PklNode.Note note -> throw new IllegalArgumentException(
				"an account entry must be a field, not a note: " + note.text()
		);
		};
	}

}
