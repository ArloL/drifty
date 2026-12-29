package io.github.arlol.githubcheck.drift;

import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

public sealed interface DriftItem {

	String path();

	String message();

	/**
	 * Returns a copy of this item under {@code newPath}. {@link DriftGroup}
	 * uses it to namespace every item under the group that produced it, so a
	 * path identifies one setting across the whole run.
	 */
	DriftItem withPath(String newPath);

	/**
	 * What a successful fix took away or gave besides, where the report is the
	 * last to know; {@code null} when there is nothing to add.
	 */
	default @Nullable String takenAway() {
		return null;
	}

	record FieldMismatch(
			String path,
			@Nullable Object wanted,
			@Nullable Object got
	) implements DriftItem {

		@Override
		public String message() {
			return path + ": want=" + wanted + " got=" + got;
		}

		@Override
		public DriftItem withPath(String newPath) {
			return new FieldMismatch(newPath, wanted, got);
		}

	}

	/**
	 * A {@link FieldMismatch} whose old value somebody may have to restore, so
	 * the report of a fix names it too: by then GitHub no longer has it.
	 */
	record Replaced(
			String path,
			@Nullable Object wanted,
			@Nullable Object got
	) implements DriftItem {

		@Override
		public String message() {
			return path + ": want=" + wanted + " got=" + got;
		}

		@Override
		public DriftItem withPath(String newPath) {
			return new Replaced(newPath, wanted, got);
		}

		@Override
		public String takenAway() {
			return "was " + got + ", now " + wanted;
		}

	}

	/**
	 * A team's parent, which hands the team's people everything it has.
	 *
	 * @param undeclared who else the run reports in the team, never empty
	 */
	record NewParent(
			String path,
			String wanted,
			@Nullable String got,
			List<String> undeclared
	) implements DriftItem {

		public NewParent {
			undeclared = List.copyOf(undeclared);
		}

		@Override
		public String message() {
			return new FieldMismatch(path, wanted, got).message();
		}

		@Override
		public DriftItem withPath(String newPath) {
			return new NewParent(newPath, wanted, got, undeclared);
		}

		@Override
		public String takenAway() {
			return "undeclared members who now have what " + wanted
					+ " has, its organization roles included: "
					+ String.join(", ", undeclared);
		}

	}

	record SetDrift(
			String path,
			Set<?> missing,
			Set<?> extra
	) implements DriftItem {

		public SetDrift {
			missing = Set.copyOf(missing);
			extra = Set.copyOf(extra);
		}

		@Override
		public String message() {
			var parts = new ArrayList<String>();
			if (!missing.isEmpty()) {
				parts.add("missing: " + sorted(missing));
			}
			if (!extra.isEmpty()) {
				parts.add("extra: " + sorted(extra));
			}
			return path + " " + String.join(", ", parts);
		}

		private static List<String> sorted(Set<?> s) {
			List<String> list = new ArrayList<>(
					s.stream().map(Object::toString).toList()
			);
			list.sort(Comparator.naturalOrder());
			return list;
		}

		@Override
		public DriftItem withPath(String newPath) {
			return new SetDrift(newPath, missing, extra);
		}

	}

	record WebhookEvents(
			String path,
			Set<String> missing,
			Set<String> extra
	) implements DriftItem {

		public WebhookEvents {
			missing = Set.copyOf(missing);
			extra = Set.copyOf(extra);
		}

		@Override
		public String message() {
			return new SetDrift(path, missing, extra).message();
		}

		@Override
		public DriftItem withPath(String newPath) {
			return new WebhookEvents(newPath, missing, extra);
		}

		@Override
		public @Nullable String takenAway() {
			return extra.isEmpty() ? null
					: "no longer sent: " + SetDrift.sorted(extra);
		}

	}

	/**
	 * A setting the config wants that GitHub will not give this repository — a
	 * wiki on a private repository of a Free account, secret scanning on a
	 * private repository whose account has no security features. Unlike a
	 * {@link FieldMismatch} no write can resolve it, so the reason is part of
	 * the message: what resolves it is a config change or a plan change.
	 */
	record Unavailable(
			String path,
			@Nullable Object wanted,
			String reason
	) implements DriftItem {

		@Override
		public String message() {
			return path + ": want=" + wanted + " unavailable: " + reason;
		}

		@Override
		public DriftItem withPath(String newPath) {
			return new Unavailable(newPath, wanted, reason);
		}

	}

	/**
	 * Something on GitHub, or in the config, that no write of drifty's reaches.
	 * There is no value to compare, so the message is the reason.
	 */
	record OutOfReach(
			String path,
			String reason
	) implements DriftItem {

		@Override
		public String message() {
			return path + ": " + reason;
		}

		@Override
		public DriftItem withPath(String newPath) {
			return new OutOfReach(newPath, reason);
		}

	}

	/**
	 * A group whose answer drifty cannot read: an error of the run and no
	 * difference from the config.
	 */
	record Unread(
			String path,
			String reason
	) implements DriftItem {

		@Override
		public String message() {
			return path + ": ERROR (" + reason + ")";
		}

		@Override
		public DriftItem withPath(String newPath) {
			return new Unread(newPath, reason);
		}

	}

	record SectionMissing(
			String path
	) implements DriftItem {

		@Override
		public String message() {
			return path + ": missing";
		}

		@Override
		public DriftItem withPath(String newPath) {
			return new SectionMissing(newPath);
		}

	}

	record UnknownSecretMissing(
			String path
	) implements DriftItem {

		@Override
		public String message() {
			return path + ": missing, and its value is unknown";
		}

		@Override
		public DriftItem withPath(String newPath) {
			return new UnknownSecretMissing(newPath);
		}

	}

	/**
	 * An item whose fix may switch protections off that the config does not
	 * mention. Whether they are on, nobody has asked GitHub.
	 *
	 * @param switches where and which, such as
	 *                 {@code in widget: secretScanning}
	 */
	record SwitchingOff(
			DriftItem item,
			String switches
	) implements DriftItem {

		@Override
		public String path() {
			return item.path();
		}

		@Override
		public String message() {
			return item.message() + "; goes off where it is on, " + switches;
		}

		@Override
		public DriftItem withPath(String newPath) {
			return new SwitchingOff(item.withPath(newPath), switches);
		}

		@Override
		public String takenAway() {
			return "now off " + switches;
		}

	}

	/**
	 * @param content what the entry holds, for one that may be written down
	 *                nowhere else; {@code null} when the path says enough
	 * @param kept    why {@code --fix} keeps the entry, for a kind of entry it
	 *                otherwise deletes, so that a check does not promise the
	 *                deletion
	 */
	record SectionExtra(
			String path,
			@Nullable String content,
			@Nullable String kept
	) implements DriftItem {

		public SectionExtra(String path) {
			this(path, null);
		}

		public SectionExtra(String path, @Nullable String content) {
			this(path, content, null);
		}

		@Override
		public String message() {
			return path + ": extra (should not exist)"
					+ (kept == null ? ""
							: ", left alone by --fix (" + kept + ")")
					+ (content == null ? "" : ": " + content);
		}

		@Override
		public DriftItem withPath(String newPath) {
			return new SectionExtra(newPath, content, kept);
		}

		@Override
		public @Nullable String takenAway() {
			return content == null ? null : "deleted " + content;
		}

	}

	record SecretMissingBaseline(
			String path
	) implements DriftItem {

		@Override
		public String message() {
			return path
					+ ": exists but has no recorded baseline (--fix pushes the configured value)";
		}

		@Override
		public DriftItem withPath(String newPath) {
			return new SecretMissingBaseline(newPath);
		}

	}

	record SecretChanged(
			String path,
			String recordedUpdatedAt,
			String actualUpdatedAt
	) implements DriftItem {

		@Override
		public String message() {
			return path + ": changed outside drifty (recorded "
					+ recordedUpdatedAt + ", now " + actualUpdatedAt + ")";
		}

		@Override
		public DriftItem withPath(String newPath) {
			return new SecretChanged(
					newPath,
					recordedUpdatedAt,
					actualUpdatedAt
			);
		}

	}

	record SecretValueChanged(
			String path
	) implements DriftItem {

		@Override
		public String message() {
			return path + ": config value changed since last push";
		}

		@Override
		public DriftItem withPath(String newPath) {
			return new SecretValueChanged(newPath);
		}

	}

}
