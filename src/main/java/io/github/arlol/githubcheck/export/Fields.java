package io.github.arlol.githubcheck.export;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Builds the members of an exported object, dropping everything that is already
 * at its schema default.
 * <p>
 * "Differs from the default" is decided here and nowhere else, so a section
 * exporter reads as a list of settings rather than a list of if-statements.
 * <p>
 * {@link #required} is the exception the schema forces: a field Pkl declares
 * without a default — {@code Repository.name}, {@code Webhook.url},
 * {@code CustomProperty.valueType} — has no default to differ from, and a file
 * that omits one does not evaluate.
 */
public final class Fields {

	private Fields() {
	}

	private static PklNode.Scalar scalar(@Nullable String value) {
		return value == null ? PklNode.Scalar.nullValue()
				: PklNode.Scalar.of(value);
	}

	public static Optional<PklNode.Member> field(
			String name,
			@Nullable String actual,
			@Nullable String defaultValue
	) {
		return Objects.equals(actual, defaultValue) ? Optional.empty()
				: Optional.of(new PklNode.Field(name, scalar(actual)));
	}

	public static Optional<PklNode.Member> field(
			String name,
			boolean actual,
			boolean defaultValue
	) {
		return actual == defaultValue ? Optional.empty()
				: Optional
						.of(new PklNode.Field(name, PklNode.Scalar.of(actual)));
	}

	public static Optional<PklNode.Member> field(
			String name,
			long actual,
			long defaultValue
	) {
		return actual == defaultValue ? Optional.empty()
				: Optional
						.of(new PklNode.Field(name, PklNode.Scalar.of(actual)));
	}

	public static Optional<PklNode.Member> field(
			String name,
			@Nullable Double actual,
			@Nullable Double defaultValue
	) {
		if (Objects.equals(actual, defaultValue)) {
			return Optional.empty();
		}
		return Optional
				.of(
						new PklNode.Field(
								name,
								actual == null ? PklNode.Scalar.nullValue()
										: PklNode.Scalar
												.of(actual.doubleValue())
						)
				);
	}

	public static Optional<PklNode.Member> field(
			String name,
			@Nullable Integer actual,
			@Nullable Integer defaultValue
	) {
		if (Objects.equals(actual, defaultValue)) {
			return Optional.empty();
		}
		return Optional.of(
				new PklNode.Field(
						name,
						actual == null ? PklNode.Scalar.nullValue()
								: PklNode.Scalar.of(actual.longValue())
				)
		);
	}

	/**
	 * A tri-state boolean whose schema default is itself nullable — GitHub
	 * omits an unset value rather than defaulting it, the way
	 * {@code BranchProtection.requireLastPushApproval} has no default of
	 * {@code true} or {@code false} to fall back to.
	 */
	public static Optional<PklNode.Member> field(
			String name,
			@Nullable Boolean actual,
			@Nullable Boolean defaultValue
	) {
		if (Objects.equals(actual, defaultValue)) {
			return Optional.empty();
		}
		return Optional
				.of(
						new PklNode.Field(
								name,
								actual == null ? PklNode.Scalar.nullValue()
										: PklNode.Scalar
												.of(actual.booleanValue())
						)
				);
	}

	/**
	 * A protection the schema leaves unset. Off is where GitHub starts, so it
	 * needs no line, and one would have {@code --fix} switch off what a team
	 * switches on later. A schema passed with {@code --schema} may have a
	 * default, and then off is written against {@code true}. Never written
	 * where nobody could read it.
	 */
	public static Optional<PklNode.Member> whenOn(
			String name,
			@Nullable Boolean actual,
			@Nullable Boolean defaultValue
	) {
		return actual == null || !actual && defaultValue == null
				? Optional.empty()
				: field(name, actual, defaultValue);
	}

	/**
	 * A right GitHub gives by default and the schema leaves unset: the
	 * counterpart of {@link #whenOn}. Written where somebody has taken it away,
	 * and never as {@code true} on its own, which would have {@code --fix} give
	 * it back.
	 */
	public static Optional<PklNode.Member> whenOff(
			String name,
			boolean actual,
			@Nullable Boolean defaultValue
	) {
		return actual && defaultValue == null ? Optional.empty()
				: field(name, Boolean.valueOf(actual), defaultValue);
	}

	/**
	 * An enum against the string the schema defaults it to. Every enum
	 * generated from a Pkl union spells its constants the way the union does,
	 * so comparing the two as text is comparing like with like.
	 */
	public static Optional<PklNode.Member> field(
			String name,
			@Nullable Enum<?> actual,
			@Nullable String defaultValue
	) {
		return field(
				name,
				actual == null ? null : actual.toString(),
				defaultValue
		);
	}

	public static Optional<PklNode.Member> required(
			String name,
			@Nullable String value
	) {
		return Optional.of(new PklNode.Field(name, scalar(value)));
	}

	/**
	 * A {@code name -> scalar value} mapping entry, unconditionally: an
	 * organization member's role, a variable's value and a collaborator's
	 * permission are all a listing key paired with GitHub's current value for
	 * it, with no schema default to diff against and drop the entry for — the
	 * mapping itself is what is present or absent, the way
	 * {@code EnvironmentExporter.variableEntries},
	 * {@code RepositoryExporter.actionsVariableEntries},
	 * {@code RepositoryExporter.collaboratorEntries} and
	 * {@code AccountExporter.memberEntry} each built this by hand before.
	 */
	public static PklNode.Member entry(String name, @Nullable String value) {
		return new PklNode.Field(name, scalar(value));
	}

	public static Optional<PklNode.Member> required(
			String name,
			boolean value
	) {
		return Optional.of(new PklNode.Field(name, PklNode.Scalar.of(value)));
	}

	public static Optional<PklNode.Member> required(String name, long value) {
		return Optional.of(new PklNode.Field(name, PklNode.Scalar.of(value)));
	}

	/**
	 * A required field whose value is sometimes absent on GitHub's side — an
	 * organization-admin bypass actor has no {@code actorId} — rather than
	 * merely optional in the schema. Writes an explicit {@code null} instead of
	 * dropping the field, since the schema still requires it.
	 */
	public static Optional<PklNode.Member> required(
			String name,
			@Nullable Long value
	) {
		return Optional.of(
				new PklNode.Field(
						name,
						value == null ? PklNode.Scalar.nullValue()
								: PklNode.Scalar.of(value.longValue())
				)
		);
	}

	/**
	 * A collection of strings, compared as a set: GitHub's ordering is not
	 * drifty's, and the checker compares these unordered too. Emitted sorted so
	 * two exports of an unchanged account are identical files.
	 * <p>
	 * Rendered as a replacement ({@code name = new Listing { … }}), not an
	 * amendment: {@code Listing} member syntax ({@code name { … }}) adds to
	 * whatever the schema default already holds rather than replacing it, so a
	 * webhook wired only to {@code pull_request} would export as wired to
	 * {@code push} too — {@code Webhook.events} is the one field in the schema
	 * whose default listing is non-empty. A replacing scalar listing typechecks
	 * with no explicit element type, unlike {@link #objects}.
	 */
	public static Optional<PklNode.Member> strings(
			String name,
			Collection<String> actual,
			Collection<String> defaultValue
	) {
		if (new HashSet<>(actual).equals(new HashSet<>(defaultValue))) {
			return Optional.empty();
		}
		return required(name, actual);
	}

	/** The same, for a listing whose being empty has to be written too. */
	public static Optional<PklNode.Member> required(
			String name,
			Collection<String> value
	) {
		List<PklNode> elements = value.stream()
				.sorted()
				.map(element -> (PklNode) PklNode.Scalar.of(element))
				.toList();
		return Optional.of(
				new PklNode.Field(name, new PklNode.Listing(elements, true))
		);
	}

	/**
	 * A listing of objects, omitted when empty — empty is its default.
	 * <p>
	 * Rendered as an amendment ({@code name { … }}), unlike {@link #strings}:
	 * replacing an object listing without an explicit element type ({@code new
	 * Listing { new { … } } }) hands every element the untyped {@code Dynamic}
	 * class, which the schema's typed listings then refuse. Amendment is safe
	 * here only because every object-typed listing in {@code config/drifty.pkl}
	 * defaults to empty — amending nothing is indistinguishable from replacing
	 * it — which is the same fact that made this the wrong choice for
	 * {@link #strings}.
	 */
	public static Optional<PklNode.Member> objects(
			String name,
			List<PklNode> elements
	) {
		return elements.isEmpty() ? Optional.empty()
				: Optional.of(
						new PklNode.Field(
								name,
								new PklNode.Listing(elements, false)
						)
				);
	}

	/** A keyed mapping, omitted when empty. */
	public static Optional<PklNode.Member> mapping(
			String name,
			List<PklNode.Member> entries
	) {
		return entries.isEmpty() ? Optional.empty()
				: Optional.of(
						new PklNode.Field(name, new PklNode.Mapping(entries))
				);
	}

	/** A nested object, omitted when nothing inside it drifted. */
	public static Optional<PklNode.Member> nested(
			String name,
			List<PklNode.Member> members
	) {
		return members.isEmpty() ? Optional.empty()
				: Optional
						.of(new PklNode.Field(name, new PklNode.Obj(members)));
	}

	public static PklNode.Member note(String text) {
		return new PklNode.Note(text);
	}

	/**
	 * A note for a check-only setting: one the comparison still runs against
	 * its default, even though nothing ever writes it. Shared by
	 * {@code OrganizationExporter}'s nine unwritable settings and
	 * {@code RepositoryExporter}'s {@code visibility}, so the equality guard
	 * lives once instead of once per caller.
	 */
	public static Optional<PklNode.Member> note(
			String text,
			@Nullable Object actual,
			@Nullable Object defaultValue
	) {
		return Objects.equals(actual, defaultValue) ? Optional.empty()
				: Optional.of(new PklNode.Note(text));
	}

	@SafeVarargs
	public static List<PklNode.Member> members(
			Optional<PklNode.Member>... candidates
	) {
		return Stream.of(candidates).flatMap(Optional::stream).toList();
	}

	/** The same, for members built in a loop beside fixed ones. */
	public static List<PklNode.Member> concat(
			List<PklNode.Member> first,
			List<PklNode.Member> second
	) {
		var all = new ArrayList<>(first);
		all.addAll(second);
		return List.copyOf(all);
	}

}
